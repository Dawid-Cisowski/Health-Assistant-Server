package com.healthassistant.medicalexams.api.dto;

public record StoredObjectVerification(
        long sizeBytes,
        String sha256Hex,
        String contentType
) {
}
