package com.healthassistant.medicalexams.api.dto;

import java.time.Instant;

public record SignedUploadUrlResult(
        String uploadUrl,
        String storageKey,
        String storageProvider,
        Instant expiresAt
) {
}
