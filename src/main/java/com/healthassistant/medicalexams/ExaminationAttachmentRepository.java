package com.healthassistant.medicalexams;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface ExaminationAttachmentRepository extends JpaRepository<ExaminationAttachment, UUID> {

    List<ExaminationAttachment> findByExaminationId(UUID examinationId);

    Optional<ExaminationAttachment> findByIdAndExaminationId(UUID id, UUID examinationId);

    Optional<ExaminationAttachment> findByExaminationIdAndSha256(UUID examinationId, String sha256);

    Optional<ExaminationAttachment> findByIdAndDeviceId(UUID id, String deviceId);

    List<ExaminationAttachment> findByUploadStatusAndCreatedAtBefore(AttachmentUploadStatus uploadStatus, Instant cutoff);
}
