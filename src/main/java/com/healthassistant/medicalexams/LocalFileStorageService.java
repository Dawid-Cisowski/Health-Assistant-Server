package com.healthassistant.medicalexams;

import com.healthassistant.medicalexams.api.FileStorageService;
import com.healthassistant.medicalexams.api.dto.AttachmentStorageResult;
import com.healthassistant.medicalexams.api.dto.SignedUploadUrlResult;
import com.healthassistant.medicalexams.api.dto.StoredObjectVerification;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(prefix = "app.medicalexams.gcs", name = "enabled", havingValue = "false", matchIfMissing = true)
class LocalFileStorageService implements FileStorageService {

    private static final int STREAM_BUFFER_SIZE = 64 * 1024;

    @Value("${app.medicalexams.storage.local-path:${java.io.tmpdir}/healthassistant/medical-exams}")
    private String localBasePath;

    @Override
    public AttachmentStorageResult store(UUID examId, String examTypeCode, String filename, String contentType, byte[] data) {
        try {
            var dir = Path.of(localBasePath, examTypeCode, examId.toString());
            Files.createDirectories(dir);
            var safeFilename = UUID.randomUUID() + "_" + sanitizeFilename(filename);
            var target = dir.resolve(safeFilename);
            Files.write(target, data);
            var storageKey = target.toString();
            log.debug("Stored file locally at: {}", storageKey);
            return new AttachmentStorageResult(storageKey, null, null, "LOCAL");
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store file locally: " + e.getMessage(), e);
        }
    }

    @Override
    public void delete(String storageKey) {
        try {
            var path = Path.of(storageKey);
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Failed to delete local file: {}", storageKey, e);
        }
    }

    @Override
    public String generateDownloadUrl(String storageKey) {
        return null; // Local files have no public URL
    }

    @Override
    public SignedUploadUrlResult generateUploadUrl(UUID examId, String examTypeCode, int year,
                                                   UUID attachmentId, String filename,
                                                   String contentType, Duration ttl) {
        throw new IllegalStateException("Signed upload URLs require GCS storage (app.medicalexams.gcs.enabled=true)");
    }

    @Override
    public Optional<StoredObjectVerification> verifyUploadedObject(String storageKey, long expectedSizeBytes) {
        try {
            var path = Path.of(storageKey);
            if (!Files.exists(path)) {
                return Optional.empty();
            }
            long actualSize = Files.size(path);
            if (actualSize != expectedSizeBytes) {
                return Optional.of(new StoredObjectVerification(actualSize, null, Files.probeContentType(path)));
            }
            var digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(path)) {
                byte[] buffer = new byte[STREAM_BUFFER_SIZE];
                int read = in.read(buffer);
                while (read != -1) {
                    digest.update(buffer, 0, read);
                    read = in.read(buffer);
                }
            }
            return Optional.of(new StoredObjectVerification(
                    actualSize, HexFormat.of().formatHex(digest.digest()), Files.probeContentType(path)));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to verify local file", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private String sanitizeFilename(String filename) {
        if (filename == null) return "file";
        return filename.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
