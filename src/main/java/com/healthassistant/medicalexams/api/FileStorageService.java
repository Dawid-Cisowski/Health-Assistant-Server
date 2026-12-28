package com.healthassistant.medicalexams.api;

import com.healthassistant.medicalexams.api.dto.AttachmentStorageResult;
import com.healthassistant.medicalexams.api.dto.SignedUploadUrlResult;
import com.healthassistant.medicalexams.api.dto.StoredObjectVerification;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

public interface FileStorageService {

    AttachmentStorageResult store(UUID examId, String examTypeCode, String filename, String contentType, byte[] data);

    void delete(String storageKey);

    /**
     * Generates a fresh time-limited download URL for an already-stored file.
     * Returns null if the storage provider does not support public URLs (e.g. LOCAL).
     */
    String generateDownloadUrl(String storageKey);

    /**
     * Generates a time-limited signed PUT URL for direct client upload to object storage.
     */
    SignedUploadUrlResult generateUploadUrl(UUID examId, String examTypeCode, int year,
                                            UUID attachmentId, String filename, String contentType, Duration ttl);

    /**
     * Verifies that an uploaded object exists in storage, returning its actual size and
     * (when size matches expectedSizeBytes) its lowercase hex SHA-256 checksum.
     * Returns empty when the object does not exist.
     */
    Optional<StoredObjectVerification> verifyUploadedObject(String storageKey, long expectedSizeBytes);
}
