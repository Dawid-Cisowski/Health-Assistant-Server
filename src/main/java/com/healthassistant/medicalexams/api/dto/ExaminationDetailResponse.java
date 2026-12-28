package com.healthassistant.medicalexams.api.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record ExaminationDetailResponse(
        UUID id,
        String examTypeCode,
        String title,
        LocalDate date,
        String status,
        String displayType,
        List<String> specialties,
        Instant performedAt,
        Instant resultsReceivedAt,
        String laboratory,
        String orderingDoctor,
        String notes,
        String summary,
        String reportText,
        String conclusions,
        String conclusionsSource,
        String recommendations,
        String source,
        String externalId,
        String sourceFileSha256,
        Instant importedAt,
        String importedBy,
        List<LabResultResponse> results,
        List<ExaminationAttachmentResponse> attachments,
        List<LinkedExaminationResponse> linkedExaminations,
        Instant createdAt,
        Instant updatedAt
) {
    public ExaminationDetailResponse withRedactedAiConclusions() {
        if (!"AI_GENERATED".equals(conclusionsSource)) {
            return this;
        }
        return new ExaminationDetailResponse(
                id, examTypeCode, title, date, status, displayType, specialties,
                performedAt, resultsReceivedAt, laboratory, orderingDoctor, notes,
                null, reportText, null, conclusionsSource, recommendations,
                source, externalId, sourceFileSha256, importedAt, importedBy,
                results, attachments, linkedExaminations, createdAt, updatedAt
        );
    }
}
