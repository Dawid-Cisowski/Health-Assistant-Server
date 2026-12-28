package com.healthassistant.medicalexams;

import com.healthassistant.medicalexams.api.ExamSource;
import com.healthassistant.medicalexams.api.FileStorageService;
import com.healthassistant.medicalexams.api.MedicalExamsFacade;
import com.healthassistant.medicalexams.api.dto.ExaminationAttachmentResponse;
import com.healthassistant.medicalexams.api.dto.ExaminationDetailResponse;
import com.healthassistant.medicalexams.api.dto.LabResultResponse;
import com.healthassistant.medicalexams.api.dto.LinkedExaminationResponse;
import com.healthassistant.medicalexams.api.dto.UpdateExaminationRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
@Slf4j
class MedicalExamMcpService {

    static final int DEFAULT_EXPORT_LIMIT = 25;
    static final int MAX_EXPORT_LIMIT = 100;

    private static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");
    private static final String DESCRIPTIVE_WITH_IMAGES = "DESCRIPTIVE_WITH_IMAGES";
    private static final Duration UPLOAD_URL_TTL = Duration.ofMinutes(15);

    private final ExaminationRepository examinationRepository;
    private final ExaminationAttachmentRepository attachmentRepository;
    private final ExamTypeDefinitionRepository examTypeRepository;
    private final MarkerDefinitionRepository markerDefinitionRepository;
    private final FileStorageService fileStorageService;
    private final MedicalExamsService medicalExamsService;
    private final MedicalExamsFacade medicalExamsFacade;
    private final Optional<HealthPillarAiService> healthPillarAiService;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;
    private final Clock clock;

    @Autowired
    MedicalExamMcpService(ExaminationRepository examinationRepository,
                          ExaminationAttachmentRepository attachmentRepository,
                          ExamTypeDefinitionRepository examTypeRepository,
                          MarkerDefinitionRepository markerDefinitionRepository,
                          FileStorageService fileStorageService,
                          MedicalExamsService medicalExamsService,
                          MedicalExamsFacade medicalExamsFacade,
                          Optional<HealthPillarAiService> healthPillarAiService,
                          PlatformTransactionManager transactionManager) {
        this(examinationRepository, attachmentRepository, examTypeRepository, markerDefinitionRepository,
                fileStorageService, medicalExamsService, medicalExamsFacade, healthPillarAiService,
                createTemplate(transactionManager, false),
                createTemplate(transactionManager, true),
                Clock.system(WARSAW));
    }

    MedicalExamMcpService(ExaminationRepository examinationRepository,
                          ExaminationAttachmentRepository attachmentRepository,
                          ExamTypeDefinitionRepository examTypeRepository,
                          MarkerDefinitionRepository markerDefinitionRepository,
                          FileStorageService fileStorageService,
                          MedicalExamsService medicalExamsService,
                          MedicalExamsFacade medicalExamsFacade,
                          Optional<HealthPillarAiService> healthPillarAiService,
                          TransactionTemplate writeTx,
                          TransactionTemplate readTx,
                          Clock clock) {
        this.examinationRepository = examinationRepository;
        this.attachmentRepository = attachmentRepository;
        this.examTypeRepository = examTypeRepository;
        this.markerDefinitionRepository = markerDefinitionRepository;
        this.fileStorageService = fileStorageService;
        this.medicalExamsService = medicalExamsService;
        this.medicalExamsFacade = medicalExamsFacade;
        this.healthPillarAiService = healthPillarAiService;
        this.writeTx = writeTx;
        this.readTx = readTx;
        this.clock = clock;
    }

    private static TransactionTemplate createTemplate(PlatformTransactionManager txManager, boolean readOnly) {
        if (txManager == null) {
            return null;
        }
        var template = new TransactionTemplate(txManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setReadOnly(readOnly);
        return template;
    }

    RecordMedicalExamResponse recordExam(String deviceId, RecordExamInput input) {
        var parsed = validateRecordInput(input);

        try {
            return inTransaction(writeTx, () -> createOrReturnExisting(deviceId, parsed));
        } catch (DataIntegrityViolationException e) {
            return inTransaction(readTx, () -> examinationRepository
                    .findByDeviceIdAndExternalIdWithDetails(deviceId, parsed.externalId())
                    .map(existing -> toRecordResponse(existing, false, null))
                    .orElseThrow(() -> e));
        }
    }

    private RecordMedicalExamResponse createOrReturnExisting(String deviceId, ParsedRecordInput parsed) {
        var existing = examinationRepository.findByDeviceIdAndExternalIdWithDetails(deviceId, parsed.externalId());
        if (existing.isPresent()) {
            var exam = existing.get();
            log.info("MCP recordMedicalExam idempotent hit: examId={}, examTypeCode={}, resultCount={}",
                    exam.getId(), exam.getExamType().getCode(), exam.getResultCount());
            return toRecordResponse(exam, false, null);
        }

        var examType = resolveExamType(parsed.examTypeCode());
        var possibleDuplicateOf = detectSoftDuplicate(deviceId, examType.getCode(), parsed.date(), parsed.results());

        boolean hasReportText = parsed.reportText() != null && !parsed.reportText().isBlank();
        boolean hasNumericResults = parsed.results().stream().anyMatch(r -> r.valueNumeric() != null);
        String displayType = (hasReportText && !hasNumericResults)
                ? DESCRIPTIVE_WITH_IMAGES
                : examType.getDisplayType();

        var exam = Examination.createFromMcp(
                deviceId,
                examType,
                parsed.externalId(),
                parsed.title(),
                parsed.date(),
                parsed.laboratory(),
                parsed.orderingDoctor(),
                parsed.specialties(),
                parsed.notes(),
                parsed.reportText(),
                parsed.conclusions(),
                parsed.source(),
                displayType,
                parsed.sourceFileSha256(),
                Instant.now(clock),
                parsed.importedBy()
        );

        int sortOrder = 1;
        for (var entry : parsed.results()) {
            var labResult = buildValidatedLabResult(exam, deviceId, entry, sortOrder++);
            exam.addResult(labResult);
        }

        if (!parsed.results().isEmpty()) {
            exam.recalculateStatus();
        }

        examinationRepository.saveAndFlush(exam);
        healthPillarAiService.ifPresent(svc -> svc.invalidateForDevice(deviceId, Instant.now(clock)));
        log.info("MCP recordMedicalExam created: examId={}, examTypeCode={}, resultCount={}, possibleDuplicate={}",
                exam.getId(), examType.getCode(), exam.getResultCount(), possibleDuplicateOf != null);
        return toRecordResponse(exam, true, possibleDuplicateOf);
    }

    private LabResult buildValidatedLabResult(Examination exam, String deviceId,
                                              ParsedResultEntry entry, int sortOrder) {
        var markerDefOpt = markerDefinitionRepository.findByCode(entry.markerCode());
        if (markerDefOpt.isEmpty()) {
            MarkerUnitValidator.validateCustomMarkerCode(entry.markerCode());
            var customResult = LabResult.create(
                    exam, deviceId, entry.markerCode(), entry.markerName(), null,
                    entry.valueNumeric(), entry.unit(),
                    entry.refRangeLow(), entry.refRangeHigh(), entry.refRangeText(),
                    null, null, entry.valueText(), sortOrder);
            if (entry.explicitFlag() != null) {
                customResult.overrideFlag(entry.explicitFlag());
            }
            return customResult;
        }

        var markerDef = markerDefOpt.get();
        var unitResolution = MarkerUnitValidator.resolveUnit(markerDef, entry.unit(), entry.valueNumeric());

        var labResult = LabResult.create(
                exam, deviceId, entry.markerCode(), entry.markerName(), null,
                entry.valueNumeric(), unitResolution.originalUnit(),
                entry.refRangeLow(), entry.refRangeHigh(), entry.refRangeText(),
                null, null, entry.valueText(), sortOrder);

        if (markerDef.getCategory() != null) {
            labResult.normalizeCategory(markerDef.getCategory());
        }
        labResult.populateDefaultRanges(
                markerDef.getRefRangeLowDefault(),
                markerDef.getRefRangeHighDefault(),
                markerDef.getRefRangeWarningHighDefault());

        if (unitResolution.conversionApplied() && unitResolution.conversionFactor() != null) {
            labResult.applyUnitConversion(unitResolution.conversionFactor(), unitResolution.canonicalUnit());
        } else if (unitResolution.canonicalUnit() != null) {
            labResult.normalizeCanonicalUnit(unitResolution.canonicalUnit(), unitResolution.originalUnit());
        }

        MarkerUnitValidator.validatePlausibility(markerDef, labResult.getValueNumeric());

        if (entry.explicitFlag() != null) {
            labResult.overrideFlag(entry.explicitFlag());
        }
        return labResult;
    }

    private UUID detectSoftDuplicate(String deviceId, String examTypeCode, LocalDate date,
                                     List<ParsedResultEntry> results) {
        var candidates = examinationRepository.findAllByDeviceIdAndExamTypeCodeAndDateWithResults(
                deviceId, examTypeCode, date);
        if (candidates.isEmpty()) {
            return null;
        }
        Set<String> incomingMarkers = results.stream()
                .map(ParsedResultEntry::markerCode)
                .collect(Collectors.toSet());

        return candidates.stream()
                .filter(candidate -> {
                    Set<String> existingMarkers = candidate.getResults().stream()
                            .map(LabResult::getMarkerCode)
                            .collect(Collectors.toSet());
                    return existingMarkers.equals(incomingMarkers);
                })
                .map(Examination::getId)
                .findFirst()
                .orElse(null);
    }

    @Transactional(readOnly = true)
    MedicalDataExportResponse exportMedicalData(String deviceId, ExportInput input) {
        var fromDate = input != null ? MedicalExamMcpInput.optionalDate("fromDate", input.fromDate()) : null;
        var toDate = input != null ? MedicalExamMcpInput.optionalDate("toDate", input.toDate()) : null;
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new MedicalExamValidationException("fromDate cannot be after toDate");
        }
        var source = input != null ? MedicalExamMcpInput.parseOptionalSource(input.source()) : null;
        var examType = input != null ? MedicalExamMcpInput.optionalText(
                "examType", input.examType(), MedicalExamMcpInput.MAX_MARKER_CODE_LENGTH) : null;
        if (examType != null) {
            examType = examType.toUpperCase(Locale.ROOT);
        }
        var cursor = input != null ? MedicalExamMcpInput.parseExportCursor(input.cursor()) : null;
        var limit = input != null
                ? MedicalExamMcpInput.optionalExportLimit(input.limit(), DEFAULT_EXPORT_LIMIT, MAX_EXPORT_LIMIT)
                : DEFAULT_EXPORT_LIMIT;

        Specification<Examination> baseSpec = buildExportSpec(deviceId, fromDate, toDate, source, examType, null);
        long totalMatching = examinationRepository.count(baseSpec);

        Specification<Examination> pageSpec = cursor == null
                ? baseSpec
                : buildExportSpec(deviceId, fromDate, toDate, source, examType, cursor);

        var page = examinationRepository.findAll(
                pageSpec,
                PageRequest.of(0, limit + 1, Sort.by(Sort.Direction.DESC, "date", "id")));
        var content = page.getContent();
        boolean hasMore = content.size() > limit;
        var pageItems = hasMore ? content.subList(0, limit) : content;

        List<ExaminationDetailResponse> examinations;
        String nextCursor = null;
        if (pageItems.isEmpty()) {
            examinations = List.of();
        } else {
            var ids = pageItems.stream().map(Examination::getId).toList();
            var loaded = examinationRepository.findAllByIdInWithDetails(ids);
            examinations = loaded.stream()
                    .map(exam -> medicalExamsService.toDetailResponse(exam).withRedactedAiConclusions())
                    .toList();
            if (hasMore) {
                var last = pageItems.getLast();
                nextCursor = new MedicalExamMcpInput.ExportCursor(last.getDate(), last.getId()).encode();
            }
        }

        log.info("MCP exportMedicalData: count={}, totalMatching={}, hasMore={}",
                examinations.size(), totalMatching, hasMore);
        return new MedicalDataExportResponse(
                Instant.now(clock),
                examinations.size(),
                totalMatching,
                hasMore,
                nextCursor,
                examinations
        );
    }

    private static Specification<Examination> buildExportSpec(String deviceId, LocalDate fromDate, LocalDate toDate,
                                                              ExamSource source, String examType,
                                                              MedicalExamMcpInput.ExportCursor cursor) {
        return (root, query, cb) -> {
            var predicates = new ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("deviceId"), deviceId));
            if (fromDate != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("date"), fromDate));
            }
            if (toDate != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("date"), toDate));
            }
            if (source != null) {
                predicates.add(cb.equal(root.get("source"), source));
            }
            if (examType != null) {
                predicates.add(cb.equal(root.get("examType").get("code"), examType));
            }
            if (cursor != null) {
                predicates.add(cb.or(
                        cb.lessThan(root.get("date"), cursor.date()),
                        cb.and(
                                cb.equal(root.get("date"), cursor.date()),
                                cb.lessThan(root.get("id"), cursor.id())
                        )
                ));
            }
            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };
    }

    @Transactional
    RequestAttachmentUploadResponse requestAttachmentUpload(String deviceId, RequestAttachmentUploadInput input) {
        if (input == null) {
            throw new MedicalExamValidationException("Upload request is required");
        }
        var examId = MedicalExamMcpInput.requiredUuid("examId", input.examId());
        var filename = MedicalExamMcpInput.requiredFilename(input.filename());
        var contentType = MedicalExamMcpInput.requiredUploadContentType(input.contentType());
        var fileSizeBytes = MedicalExamMcpInput.requiredFileSizeBytes(input.fileSizeBytes());
        var sha256 = MedicalExamMcpInput.requiredSha256(input.sha256());

        var exam = examinationRepository.findByDeviceIdAndIdWithDetails(deviceId, examId)
                .orElseThrow(() -> new ExaminationNotFoundException(examId));

        var duplicate = attachmentRepository.findByExaminationIdAndSha256(examId, sha256);
        if (duplicate.isPresent()) {
            var existing = duplicate.get();
            log.info("MCP requestMedicalExamAttachmentUpload deduplicated: examId={}, attachmentId={}",
                    examId, existing.getId());
            return new RequestAttachmentUploadResponse(
                    existing.getId(),
                    examId,
                    existing.getStorageKey(),
                    null,
                    null,
                    existing.getContentType(),
                    0L,
                    existing.getUploadStatus().name(),
                    true
            );
        }

        boolean isPrimary = input.isPrimary() != null
                ? input.isPrimary()
                : exam.getAttachments().isEmpty();

        var attachmentId = UUID.randomUUID();
        var signed = fileStorageService.generateUploadUrl(
                examId,
                exam.getExamType().getCode(),
                exam.getDate().getYear(),
                attachmentId,
                filename,
                contentType,
                UPLOAD_URL_TTL
        );

        var attachment = ExaminationAttachment.createPending(
                attachmentId,
                exam,
                deviceId,
                filename,
                contentType,
                fileSizeBytes,
                signed.storageProvider(),
                signed.storageKey(),
                sha256,
                isPrimary,
                Instant.now(clock)
        );
        exam.addAttachment(attachment);
        examinationRepository.save(exam);

        log.info("MCP requestMedicalExamAttachmentUpload created pending: examId={}, attachmentId={}",
                examId, attachmentId);
        return new RequestAttachmentUploadResponse(
                attachmentId,
                examId,
                signed.storageKey(),
                signed.uploadUrl(),
                "PUT",
                contentType,
                UPLOAD_URL_TTL.toSeconds(),
                AttachmentUploadStatus.PENDING.name(),
                false
        );
    }

    @Transactional
    ConfirmAttachmentUploadResponse confirmAttachmentUpload(String deviceId, String attachmentIdRaw) {
        var attachmentId = MedicalExamMcpInput.requiredUuid("attachmentId", attachmentIdRaw);
        var attachment = attachmentRepository.findByIdAndDeviceId(attachmentId, deviceId)
                .orElseThrow(() -> new AttachmentNotFoundException(attachmentId));

        var exam = attachment.getExamination();
        var examId = exam.getId();
        if (attachment.isReady()) {
            var publicUrl = medicalExamsService.resolveAttachmentPublicUrl(attachment);
            log.info("MCP confirmMedicalExamAttachmentUpload already ready: examId={}, attachmentId={}",
                    examId, attachmentId);
            return new ConfirmAttachmentUploadResponse(
                    attachment.getId(),
                    examId,
                    attachment.getFilename(),
                    attachment.getContentType(),
                    attachment.getFileSizeBytes(),
                    attachment.getSha256(),
                    attachment.isPrimary(),
                    AttachmentUploadStatus.READY.name(),
                    publicUrl,
                    true
            );
        }

        var verification = fileStorageService
                .verifyUploadedObject(attachment.getStorageKey(), attachment.getFileSizeBytes())
                .orElseThrow(() -> new MedicalExamValidationException(
                        "Uploaded object not found in storage for attachment " + attachmentId
                                + ". Upload the file to uploadUrl before confirming."));

        if (verification.sizeBytes() != attachment.getFileSizeBytes()) {
            throw new MedicalExamValidationException(
                    "Uploaded file size mismatch: expected " + attachment.getFileSizeBytes()
                            + " bytes, found " + verification.sizeBytes() + " bytes");
        }
        if (attachment.getSha256() != null
                && (verification.sha256Hex() == null
                || !attachment.getSha256().equalsIgnoreCase(verification.sha256Hex()))) {
            throw new MedicalExamValidationException("Uploaded file SHA-256 checksum does not match expected hash");
        }

        var downloadUrl = fileStorageService.generateDownloadUrl(attachment.getStorageKey());
        attachment.markReady(downloadUrl);
        if (attachment.isPrimary()) {
            exam.setSourceFileSha256IfAbsent(attachment.getSha256());
        }
        attachmentRepository.save(attachment);

        log.info("MCP confirmMedicalExamAttachmentUpload confirmed: examId={}, attachmentId={}", examId, attachmentId);
        return new ConfirmAttachmentUploadResponse(
                attachment.getId(),
                examId,
                attachment.getFilename(),
                attachment.getContentType(),
                attachment.getFileSizeBytes(),
                attachment.getSha256(),
                attachment.isPrimary(),
                AttachmentUploadStatus.READY.name(),
                downloadUrl,
                true
        );
    }

    @Transactional
    DeleteMedicalExamResponse deleteExam(String deviceId, String examIdRaw) {
        var examId = MedicalExamMcpInput.requiredUuid("examId", examIdRaw);
        medicalExamsFacade.deleteExamination(deviceId, examId);
        log.info("MCP deleteMedicalExam deleted: examId={}", examId);
        return new DeleteMedicalExamResponse(true, examId);
    }

    @Transactional
    ExaminationDetailResponse updateExam(String deviceId, UpdateExamInput input) {
        if (input == null) {
            throw new MedicalExamValidationException("Update request is required");
        }
        var examId = MedicalExamMcpInput.requiredUuid("examId", input.examId());
        var today = LocalDate.now(clock);
        var title = input.title() != null
                ? MedicalExamMcpInput.requiredText("title", input.title(), MedicalExamMcpInput.MAX_TITLE_LENGTH)
                : null;
        var date = MedicalExamMcpInput.optionalPastOrPresentDate("date", input.date(), today);
        var laboratory = MedicalExamMcpInput.optionalText("laboratory", input.laboratory(), MedicalExamMcpInput.MAX_SHORT_TEXT_LENGTH);
        var orderingDoctor = MedicalExamMcpInput.optionalText("orderingDoctor", input.orderingDoctor(), MedicalExamMcpInput.MAX_SHORT_TEXT_LENGTH);
        var notes = input.notes();
        var summary = input.summary();
        var reportText = input.reportText();
        if (reportText != null && reportText.length() > MedicalExamMcpInput.MAX_REPORT_TEXT_LENGTH) {
            throw new MedicalExamValidationException(
                    "reportText exceeds maximum length of " + MedicalExamMcpInput.MAX_REPORT_TEXT_LENGTH + " characters");
        }
        var conclusions = input.conclusions();
        var recommendations = input.recommendations();

        if (title == null && date == null && laboratory == null && orderingDoctor == null
                && notes == null && summary == null && reportText == null
                && conclusions == null && recommendations == null) {
            throw new MedicalExamValidationException("At least one field to update must be provided");
        }

        var request = new UpdateExaminationRequest(
                title, date, null, null, laboratory, orderingDoctor,
                notes, summary, reportText, conclusions, recommendations);
        var updated = medicalExamsFacade.updateExamination(deviceId, examId, request);
        log.info("MCP updateMedicalExam updated: examId={}", examId);
        return updated.withRedactedAiConclusions();
    }

    private ExamTypeDefinition resolveExamType(String examTypeCode) {
        return examTypeRepository.findById(examTypeCode)
                .orElseThrow(() -> {
                    var allowed = examTypeRepository.findAllByOrderBySortOrderAsc().stream()
                            .map(ExamTypeDefinition::getCode)
                            .toList();
                    return new MedicalExamValidationException(
                            "Unknown examTypeCode '" + examTypeCode + "'. Allowed values: "
                                    + String.join(", ", allowed));
                });
    }

    private ParsedRecordInput validateRecordInput(RecordExamInput input) {
        if (input == null) {
            throw new MedicalExamValidationException("Examination payload is required");
        }
        var today = LocalDate.now(clock);
        var externalId = MedicalExamMcpInput.requiredText(
                "externalId", input.externalId(), MedicalExamMcpInput.MAX_EXTERNAL_ID_LENGTH);
        var examTypeCode = MedicalExamMcpInput.requiredText(
                "examTypeCode", input.examTypeCode(), MedicalExamMcpInput.MAX_MARKER_CODE_LENGTH)
                .toUpperCase(Locale.ROOT);
        var title = MedicalExamMcpInput.requiredText(
                "title", input.title(), MedicalExamMcpInput.MAX_TITLE_LENGTH);
        var date = MedicalExamMcpInput.requiredPastOrPresentDate("date", input.date(), today);
        var laboratory = MedicalExamMcpInput.optionalText(
                "laboratory", input.laboratory(), MedicalExamMcpInput.MAX_SHORT_TEXT_LENGTH);
        var orderingDoctor = MedicalExamMcpInput.optionalText(
                "orderingDoctor", input.orderingDoctor(), MedicalExamMcpInput.MAX_SHORT_TEXT_LENGTH);
        var specialties = MedicalExamMcpInput.optionalSpecialties(input.specialties());
        var reportText = MedicalExamMcpInput.optionalLongText(
                "reportText", input.reportText(), MedicalExamMcpInput.MAX_REPORT_TEXT_LENGTH);
        var conclusions = MedicalExamMcpInput.optionalLongText(
                "conclusions", input.conclusions(), MedicalExamMcpInput.MAX_REPORT_TEXT_LENGTH);
        var notes = MedicalExamMcpInput.optionalLongText(
                "notes", input.notes(), MedicalExamMcpInput.MAX_REPORT_TEXT_LENGTH);
        var source = MedicalExamMcpInput.parseSource(input.source());
        var sourceFileSha256 = MedicalExamMcpInput.optionalSha256("sourceFileSha256", input.sourceFileSha256());
        var importedBy = MedicalExamMcpInput.optionalText("importedBy", input.importedBy(), 100);

        var parsedResults = parseResults(input.results());
        return new ParsedRecordInput(
                externalId, examTypeCode, title, date, laboratory, orderingDoctor,
                specialties, reportText, conclusions, notes, source,
                sourceFileSha256, importedBy, parsedResults);
    }

    private List<ParsedResultEntry> parseResults(List<ResultInput> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        if (results.size() > MedicalExamMcpInput.MAX_RESULTS) {
            throw new MedicalExamValidationException(
                    "Too many results: " + results.size() + ", maximum allowed per call is "
                            + MedicalExamMcpInput.MAX_RESULTS);
        }
        var parsed = new ArrayList<ParsedResultEntry>(results.size());
        for (int i = 0; i < results.size(); i++) {
            var item = results.get(i);
            var prefix = "results[" + i + "].";
            if (item == null) {
                throw new MedicalExamValidationException("results[" + i + "] must not be null");
            }
            var markerCode = MedicalExamMcpInput.requiredText(
                    prefix + "markerCode", item.markerCode(), MedicalExamMcpInput.MAX_MARKER_CODE_LENGTH);
            var markerName = MedicalExamMcpInput.requiredText(
                    prefix + "markerName", item.markerName(), MedicalExamMcpInput.MAX_SHORT_TEXT_LENGTH);
            var valueNumeric = MedicalExamMcpInput.optionalDecimal(prefix + "valueNumeric", item.valueNumeric());
            var valueText = MedicalExamMcpInput.optionalText(
                    prefix + "valueText", item.valueText(), MedicalExamMcpInput.MAX_VALUE_TEXT_LENGTH);
            if (valueNumeric == null && valueText == null) {
                throw new MedicalExamValidationException(
                        "results[" + i + "] must provide either valueNumeric or valueText");
            }
            var unit = MedicalExamMcpInput.optionalText(prefix + "unit", item.unit(), MedicalExamMcpInput.MAX_UNIT_LENGTH);
            var refLow = MedicalExamMcpInput.optionalDecimal(prefix + "refRangeLow", item.refRangeLow());
            var refHigh = MedicalExamMcpInput.optionalDecimal(prefix + "refRangeHigh", item.refRangeHigh());
            if (refLow != null && refHigh != null && refLow.compareTo(refHigh) >= 0) {
                throw new MedicalExamValidationException(
                        "results[" + i + "].refRangeLow must be strictly less than refRangeHigh");
            }
            var refRangeText = MedicalExamMcpInput.optionalText(
                    prefix + "refRangeText", item.refRangeText(), MedicalExamMcpInput.MAX_SHORT_TEXT_LENGTH);
            var flag = MedicalExamMcpInput.optionalFlag(prefix + "flag", item.flag());
            parsed.add(new ParsedResultEntry(
                    markerCode, markerName, valueNumeric, valueText, unit, refLow, refHigh, refRangeText, flag));
        }
        return List.copyOf(parsed);
    }

    private RecordMedicalExamResponse toRecordResponse(Examination exam, boolean created, UUID possibleDuplicateOf) {
        var detail = medicalExamsService.toDetailResponse(exam).withRedactedAiConclusions();
        return new RecordMedicalExamResponse(
                detail.id(),
                detail.examTypeCode(),
                detail.title(),
                detail.date(),
                detail.status(),
                detail.displayType(),
                detail.specialties(),
                detail.performedAt(),
                detail.resultsReceivedAt(),
                detail.laboratory(),
                detail.orderingDoctor(),
                detail.notes(),
                detail.summary(),
                detail.reportText(),
                detail.conclusions(),
                detail.conclusionsSource(),
                detail.recommendations(),
                detail.source(),
                detail.externalId(),
                detail.sourceFileSha256(),
                detail.importedAt(),
                detail.importedBy(),
                detail.results(),
                detail.attachments(),
                detail.linkedExaminations(),
                exam.getResultCount(),
                exam.getAbnormalCount(),
                created,
                possibleDuplicateOf,
                detail.createdAt(),
                detail.updatedAt()
        );
    }

    private <T> T inTransaction(TransactionTemplate template, Supplier<T> action) {
        if (template == null) {
            return action.get();
        }
        return template.execute(status -> action.get());
    }

    record RecordExamInput(
            String externalId,
            String examTypeCode,
            String title,
            String date,
            String laboratory,
            String orderingDoctor,
            List<String> specialties,
            String reportText,
            String conclusions,
            String notes,
            String source,
            String sourceFileSha256,
            String importedBy,
            List<ResultInput> results
    ) {
        @SuppressWarnings("PMD.UnusedAssignment")
        RecordExamInput {
            specialties = specialties == null ? null : Collections.unmodifiableList(new ArrayList<>(specialties));
            results = results == null ? null : Collections.unmodifiableList(new ArrayList<>(results));
        }
    }

    record ResultInput(
            String markerCode,
            String markerName,
            Object valueNumeric,
            String valueText,
            String unit,
            Object refRangeLow,
            Object refRangeHigh,
            String refRangeText,
            String flag
    ) {
    }

    record ExportInput(
            String fromDate,
            String toDate,
            String source,
            String examType,
            String cursor,
            Object limit
    ) {
    }

    record RequestAttachmentUploadInput(
            String examId,
            String filename,
            String contentType,
            Object fileSizeBytes,
            String sha256,
            Boolean isPrimary
    ) {
    }

    record UpdateExamInput(
            String examId,
            String title,
            String date,
            String laboratory,
            String orderingDoctor,
            String notes,
            String summary,
            String reportText,
            String conclusions,
            String recommendations
    ) {
    }

    private record ParsedRecordInput(
            String externalId,
            String examTypeCode,
            String title,
            LocalDate date,
            String laboratory,
            String orderingDoctor,
            List<String> specialties,
            String reportText,
            String conclusions,
            String notes,
            ExamSource source,
            String sourceFileSha256,
            String importedBy,
            List<ParsedResultEntry> results
    ) {
    }

    private record ParsedResultEntry(
            String markerCode,
            String markerName,
            BigDecimal valueNumeric,
            String valueText,
            String unit,
            BigDecimal refRangeLow,
            BigDecimal refRangeHigh,
            String refRangeText,
            ResultFlag explicitFlag
    ) {
    }

    record RecordMedicalExamResponse(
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
            int resultCount,
            int abnormalCount,
            boolean created,
            UUID possibleDuplicateOf,
            Instant createdAt,
            Instant updatedAt
    ) {
        @SuppressWarnings("PMD.UnusedAssignment")
        RecordMedicalExamResponse {
            specialties = specialties == null ? List.of() : List.copyOf(specialties);
            results = results == null ? List.of() : List.copyOf(results);
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
            linkedExaminations = linkedExaminations == null ? List.of() : List.copyOf(linkedExaminations);
        }
    }

    record MedicalDataExportResponse(
            Instant exportedAt,
            int count,
            long totalMatching,
            boolean hasMore,
            String nextCursor,
            List<ExaminationDetailResponse> examinations
    ) {
        @SuppressWarnings("PMD.UnusedAssignment")
        MedicalDataExportResponse {
            examinations = examinations == null ? List.of() : List.copyOf(examinations);
        }
    }

    record RequestAttachmentUploadResponse(
            UUID attachmentId,
            UUID examId,
            String objectPath,
            String uploadUrl,
            String httpMethod,
            String contentType,
            long expiresInSeconds,
            String status,
            boolean alreadyExists
    ) {
    }

    record ConfirmAttachmentUploadResponse(
            UUID attachmentId,
            UUID examId,
            String filename,
            String contentType,
            long fileSizeBytes,
            String sha256,
            boolean isPrimary,
            String status,
            String publicUrl,
            boolean confirmed
    ) {
    }

    record DeleteMedicalExamResponse(
            boolean deleted,
            UUID examId
    ) {
    }
}
