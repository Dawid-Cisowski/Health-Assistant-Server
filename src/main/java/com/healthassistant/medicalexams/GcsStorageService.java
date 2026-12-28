package com.healthassistant.medicalexams;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.cloud.ReadChannel;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.HttpMethod;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageOptions;
import com.healthassistant.medicalexams.api.FileStorageService;
import com.healthassistant.medicalexams.api.dto.AttachmentStorageResult;
import com.healthassistant.medicalexams.api.dto.SignedUploadUrlResult;
import com.healthassistant.medicalexams.api.dto.StoredObjectVerification;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.Year;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
@ConditionalOnProperty(prefix = "app.medicalexams.gcs", name = "enabled", havingValue = "true")
class GcsStorageService implements FileStorageService {

    private static final int STREAM_BUFFER_SIZE = 64 * 1024;

    @Value("${app.medicalexams.gcs.bucket-name}")
    private String bucketName;

    @Value("${app.medicalexams.gcs.credentials-json:}")
    private String credentialsJson;

    @Value("${app.medicalexams.gcs.credentials-file:}")
    private String credentialsFile;

    @Value("${app.medicalexams.gcs.signed-url-hours:168}")
    private int signedUrlHours;

    private volatile Storage storage;

    @Autowired
    GcsStorageService() {
    }

    GcsStorageService(Storage storage, String bucketName, int signedUrlHours) {
        this.storage = storage;
        this.bucketName = bucketName;
        this.signedUrlHours = signedUrlHours;
    }

    private Storage getStorage() {
        if (storage == null) {
            synchronized (this) {
                if (storage == null) {
                    try {
                        var builder = StorageOptions.newBuilder();
                        if (credentialsJson != null && !credentialsJson.isBlank()) {
                            var stream = new ByteArrayInputStream(credentialsJson.getBytes(StandardCharsets.UTF_8));
                            builder.setCredentials(GoogleCredentials.fromStream(stream));
                        } else if (credentialsFile != null && !credentialsFile.isBlank()) {
                            try (var stream = new FileInputStream(credentialsFile)) {
                                builder.setCredentials(GoogleCredentials.fromStream(stream));
                            }
                        }
                        storage = builder.build().getService();
                        log.info("GCS storage initialized for bucket: {}", bucketName);
                    } catch (IOException e) {
                        throw new UncheckedIOException("Failed to initialize GCS storage", e);
                    }
                }
            }
        }
        return storage;
    }

    @Override
    public AttachmentStorageResult store(UUID examId, String examTypeCode,
                                         String filename, String contentType, byte[] data) {
        var objectName = buildObjectName(examTypeCode, Year.now().getValue(), examId, UUID.randomUUID(), filename);
        var blobId = BlobId.of(bucketName, objectName);
        var blobInfo = BlobInfo.newBuilder(blobId)
                .setContentType(contentType)
                .build();

        getStorage().create(blobInfo, data);
        log.debug("Uploaded file to GCS bucket {}", bucketName);

        var signedUrl = generateSignedUrl(blobInfo);
        return new AttachmentStorageResult(objectName, signedUrl, null, "GCS");
    }

    @Override
    public void delete(String storageKey) {
        try {
            getStorage().delete(bucketName, storageKey);
            log.debug("Deleted GCS object from bucket {}", bucketName);
        } catch (Exception e) {
            log.warn("Failed to delete GCS object", e);
        }
    }

    @Override
    public String generateDownloadUrl(String storageKey) {
        var blobInfo = BlobInfo.newBuilder(BlobId.of(bucketName, storageKey)).build();
        return generateSignedUrl(blobInfo);
    }

    @Override
    public SignedUploadUrlResult generateUploadUrl(UUID examId, String examTypeCode, int year,
                                                   UUID attachmentId, String filename,
                                                   String contentType, Duration ttl) {
        var objectName = buildObjectName(examTypeCode, year, examId, attachmentId, filename);
        var blobInfo = BlobInfo.newBuilder(BlobId.of(bucketName, objectName))
                .setContentType(contentType)
                .build();

        var url = getStorage().signUrl(
                blobInfo,
                ttl.toSeconds(),
                TimeUnit.SECONDS,
                Storage.SignUrlOption.httpMethod(HttpMethod.PUT),
                Storage.SignUrlOption.withV4Signature(),
                Storage.SignUrlOption.withContentType());

        return new SignedUploadUrlResult(url.toString(), objectName, "GCS", Instant.now().plus(ttl));
    }

    @Override
    public Optional<StoredObjectVerification> verifyUploadedObject(String storageKey, long expectedSizeBytes) {
        var blob = getStorage().get(BlobId.of(bucketName, storageKey));
        if (blob == null || !blob.exists()) {
            return Optional.empty();
        }
        long actualSize = blob.getSize();
        if (actualSize != expectedSizeBytes) {
            return Optional.of(new StoredObjectVerification(actualSize, null, blob.getContentType()));
        }
        try (ReadChannel reader = blob.reader()) {
            var digest = MessageDigest.getInstance("SHA-256");
            var buffer = ByteBuffer.allocate(STREAM_BUFFER_SIZE);
            long totalRead = 0L;
            int bytesRead = reader.read(buffer);
            while (bytesRead != -1) {
                buffer.flip();
                digest.update(buffer);
                totalRead += bytesRead;
                buffer.clear();
                bytesRead = reader.read(buffer);
            }
            var sha256Hex = HexFormat.of().formatHex(digest.digest());
            return Optional.of(new StoredObjectVerification(totalRead, sha256Hex, blob.getContentType()));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to verify uploaded GCS object", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    static String buildObjectName(String examTypeCode, int year, UUID examId, UUID fileId, String filename) {
        var safe = filename != null
                ? filename.replaceAll("[^a-zA-Z0-9._-]", "_")
                : "file";
        return "medical-exams/%s/%d/%s/%s_%s"
                .formatted(examTypeCode, year, examId, fileId, safe);
    }

    private String generateSignedUrl(BlobInfo blobInfo) {
        try {
            return getStorage().signUrl(blobInfo, signedUrlHours, TimeUnit.HOURS,
                    Storage.SignUrlOption.withV4Signature()).toString();
        } catch (Exception e) {
            log.warn("Could not generate signed URL (requires Service Account credentials): {}",
                    e.getMessage());
            return null;
        }
    }
}
