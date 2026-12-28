package com.healthassistant.medicalexams;

import com.healthassistant.medicalexams.api.FileStorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Component
@Slf4j
class PendingAttachmentCleanupScheduler {

    static final Duration PENDING_TTL = Duration.ofHours(24);

    private final ExaminationAttachmentRepository attachmentRepository;
    private final FileStorageService fileStorageService;
    private final Clock clock;

    @Autowired
    PendingAttachmentCleanupScheduler(ExaminationAttachmentRepository attachmentRepository,
                                      FileStorageService fileStorageService) {
        this(attachmentRepository, fileStorageService, Clock.systemUTC());
    }

    PendingAttachmentCleanupScheduler(ExaminationAttachmentRepository attachmentRepository,
                                      FileStorageService fileStorageService,
                                      Clock clock) {
        this.attachmentRepository = attachmentRepository;
        this.fileStorageService = fileStorageService;
        this.clock = clock;
    }

    @Scheduled(cron = "0 15 * * * *")
    @Transactional
    public int cleanupExpiredPendingAttachments() {
        var cutoff = Instant.now(clock).minus(PENDING_TTL);
        var expired = attachmentRepository.findByUploadStatusAndCreatedAtBefore(
                AttachmentUploadStatus.PENDING, cutoff);
        if (expired.isEmpty()) {
            log.debug("No expired pending medical exam attachments to clean up");
            return 0;
        }
        expired.stream()
                .map(ExaminationAttachment::getStorageKey)
                .filter(key -> key != null && !key.isBlank())
                .forEach(fileStorageService::delete);
        attachmentRepository.deleteAll(expired);
        log.info("Cleaned up {} expired pending medical exam attachments", expired.size());
        return expired.size();
    }
}
