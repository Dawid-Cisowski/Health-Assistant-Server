package com.healthassistant.medicalexams

import com.healthassistant.medicalexams.MedicalExamMcpService.RecordExamInput
import com.healthassistant.medicalexams.MedicalExamMcpService.RequestAttachmentUploadInput
import com.healthassistant.medicalexams.MedicalExamMcpService.ResultInput
import com.healthassistant.medicalexams.api.ExamSource
import com.healthassistant.medicalexams.api.FileStorageService
import com.healthassistant.medicalexams.api.MedicalExamsFacade
import com.healthassistant.medicalexams.api.dto.StoredObjectVerification
import org.springframework.dao.DataIntegrityViolationException
import spock.lang.Specification
import spock.lang.Title

import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Title("MedicalExamMcpService - provenance, unit conversion, plausibility, soft duplicates, idempotency, attachments")
class MedicalExamMcpServiceSpec extends Specification {

    private static final String DEVICE_ID = "mcp-test-device"
    private static final Instant FIXED_NOW = Instant.parse("2026-12-28T12:00:00Z")
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC)

    ExaminationRepository examinationRepository = Mock()
    ExaminationAttachmentRepository attachmentRepository = Mock()
    ExamTypeDefinitionRepository examTypeRepository = Mock()
    MarkerDefinitionRepository markerDefinitionRepository = Mock()
    ExaminationLinkRepository examinationLinkRepository = Mock()
    FileStorageService fileStorageService = Mock()
    MedicalExamsFacade medicalExamsFacade = Mock()
    HealthPillarService healthPillarService = Mock()
    LabResultRepository labResultRepository = Mock()

    MedicalExamsService medicalExamsService
    MedicalExamMcpService service

    Map<String, MarkerDefinition> markerDefs = [:]
    List<Examination> duplicateCandidates = []

    def setup() {
        markerDefs.clear()
        duplicateCandidates = []
        medicalExamsService = new MedicalExamsService(
                examinationRepository, labResultRepository, attachmentRepository,
                examTypeRepository, markerDefinitionRepository, fileStorageService,
                examinationLinkRepository, healthPillarService, Optional.empty())
        service = new MedicalExamMcpService(
                examinationRepository, attachmentRepository, examTypeRepository,
                markerDefinitionRepository, fileStorageService, medicalExamsService,
                medicalExamsFacade, Optional.empty(), null, null, FIXED_CLOCK)
        examinationLinkRepository.findAllLinksForExamination(_) >> []
        examinationRepository.findAllByDeviceIdAndExamTypeCodeAndDateWithResults(_, _, _) >> { duplicateCandidates }
        markerDefinitionRepository.findByCode(_) >> { String code -> Optional.ofNullable(markerDefs[code]) }
    }

    private static ExamTypeDefinition examType(String code, String displayType, List<String> specialties) {
        def defn = new ExamTypeDefinition()
        defn.@code = code
        defn.@namePl = code
        defn.@displayType = displayType
        defn.@specialties = specialties
        defn.@category = "LAB_TEST"
        defn.@sortOrder = 10
        return defn
    }

    private static MarkerDefinition markerDef(String code, String category, String standardUnit,
                                              Map<String, Double> conversions,
                                              BigDecimal refLow, BigDecimal refHigh,
                                              BigDecimal plausibleMin, BigDecimal plausibleMax) {
        def md = new MarkerDefinition()
        md.@code = code
        md.@namePl = code
        md.@category = category
        md.@standardUnit = standardUnit
        md.@unitConversions = conversions
        md.@refRangeLowDefault = refLow
        md.@refRangeHighDefault = refHigh
        md.@plausibleMin = plausibleMin
        md.@plausibleMax = plausibleMax
        return md
    }

    // ==================== VALIDATION ====================

    def "rejects unknown examTypeCode and includes allowed codes in error message"() {
        given:
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "ext-1") >> Optional.empty()
        examTypeRepository.findById("UNKNOWN_TYPE") >> Optional.empty()
        examTypeRepository.findAllByOrderBySortOrderAsc() >> [
                examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"]),
                examType("COLONOSCOPY", "ENDOSCOPY", ["GASTROENTEROLOGY"])
        ]

        when:
        service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-1", "UNKNOWN_TYPE", "Badanie", "2026-12-20",
                null, null, null, null, null, null, null, null, null, null))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("UNKNOWN_TYPE")
        ex.message.contains("MORPHOLOGY")
        ex.message.contains("COLONOSCOPY")
    }

    def "rejects result with neither valueNumeric nor valueText"() {
        when:
        service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-2", "MORPHOLOGY", "Morfologia", "2026-12-20",
                null, null, null, null, null, null, null, null, null,
                [new ResultInput("WBC", "Leukocyty", null, null, "tys/ul", 4.0, 10.0, null, null)]))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("valueNumeric")
        ex.message.contains("valueText")
    }

    def "rejects result where refRangeLow >= refRangeHigh"() {
        when:
        service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-range", "MORPHOLOGY", "Morfologia", "2026-12-20",
                null, null, null, null, null, null, null, null, null,
                [new ResultInput("WBC", "Leukocyty", 6.0, null, "tys/ul", 10.0, 10.0, null, null)]))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("refRangeLow")
    }

    def "rejects more than 200 results in a single call"() {
        given:
        def tooMany = (1..201).collect { i ->
            new ResultInput("OTHER_${i}", "Marker ${i}", 1.0, null, null, null, null, null, null)
        }

        when:
        service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-201", "MORPHOLOGY", "Za dużo wyników", "2026-12-20",
                null, null, null, null, null, null, null, null, null, tooMany))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("200")
    }

    def "rejects future exam date"() {
        when:
        service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-future", "MORPHOLOGY", "Przyszłe badanie", "2026-12-29",
                null, null, null, null, null, null, null, null, null, null))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("future")
    }

    // ==================== UNITS, PLAUSIBILITY & CUSTOM MARKERS ====================

    def "converts marker unit to canonical and preserves originalValueNumeric, originalUnit, conversionApplied"() {
        given:
        def lipid = examType("LIPID_PANEL", "LAB_RESULTS_TABLE", ["CARDIOLOGY"])
        def cholDef = markerDef("CHOL", "LIPID_PANEL", "mg/dL", ["mmol/l": 38.67d], null, 200.0, 40.0, 1000.0)
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "ext-chol") >> Optional.empty()
        examTypeRepository.findById("LIPID_PANEL") >> Optional.of(lipid)
        markerDefs["CHOL"] = cholDef

        when:
        def response = service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-chol", "LIPID_PANEL", "Lipidogram", "2026-12-20",
                "Diagnostyka", null, null, null, null, null, null, "a" * 64, "rex",
                [new ResultInput("CHOL", "Cholesterol całkowity", 5.5, null, "mmol/L", null, 5.2, null, null)]))

        then:
        1 * examinationRepository.saveAndFlush(_)
        response.created()
        response.sourceFileSha256() == "a" * 64
        response.importedBy() == "rex"
        response.importedAt() == FIXED_NOW
        def chol = response.results()[0]
        chol.unit() == "mg/dL"
        chol.originalUnit() == "mmol/L"
        chol.originalValueNumeric() == new BigDecimal("5.5")
        chol.conversionApplied()
        chol.valueNumeric() == new BigDecimal("212.6850")
        chol.flag() == "HIGH"
    }

    def "rejects unsupported unit for known marker without saving"() {
        given:
        def lipid = examType("LIPID_PANEL", "LAB_RESULTS_TABLE", ["CARDIOLOGY"])
        def cholDef = markerDef("CHOL", "LIPID_PANEL", "mg/dL", ["mmol/l": 38.67d], null, 200.0, 40.0, 1000.0)
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "ext-bad-unit") >> Optional.empty()
        examTypeRepository.findById("LIPID_PANEL") >> Optional.of(lipid)
        markerDefs["CHOL"] = cholDef

        when:
        service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-bad-unit", "LIPID_PANEL", "Lipidogram", "2026-12-20",
                null, null, null, null, null, null, null, null, null,
                [new ResultInput("CHOL", "Cholesterol", 5.5, null, "kg/L", null, null, null, null)]))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("Unsupported unit")
        ex.message.contains("CHOL")
        0 * examinationRepository.saveAndFlush(_)
    }

    def "rejects physiologically implausible value (e.g. mmol/L value labeled mg/dL) without saving"() {
        given:
        def lipid = examType("LIPID_PANEL", "LAB_RESULTS_TABLE", ["CARDIOLOGY"])
        def cholDef = markerDef("CHOL", "LIPID_PANEL", "mg/dL", ["mmol/l": 38.67d], null, 200.0, 40.0, 1000.0)
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "ext-implausible") >> Optional.empty()
        examTypeRepository.findById("LIPID_PANEL") >> Optional.of(lipid)
        markerDefs["CHOL"] = cholDef

        when:
        service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-implausible", "LIPID_PANEL", "Lipidogram", "2026-12-20",
                null, null, null, null, null, null, null, null, null,
                [new ResultInput("CHOL", "Cholesterol", 5.2, null, "mg/dL", null, null, null, null)]))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("plausibility")
        0 * examinationRepository.saveAndFlush(_)
    }

    def "rejects unknown marker code without OTHER_ prefix"() {
        given:
        def morphology = examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"])
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "ext-unknown-marker") >> Optional.empty()
        examTypeRepository.findById("MORPHOLOGY") >> Optional.of(morphology)

        when:
        service.recordExam(DEVICE_ID, new RecordExamInput(
                "ext-unknown-marker", "MORPHOLOGY", "Morfologia", "2026-12-20",
                null, null, null, null, null, null, null, null, null,
                [new ResultInput("MY_MADE_UP_MARKER", "Custom", 10.0, null, "U/L", null, null, null, null)]))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("OTHER_")
        0 * examinationRepository.saveAndFlush(_)
    }

    // ==================== SOFT DUPLICATE DETECTION ====================

    def "warns with possibleDuplicateOf when same examTypeCode, date, and marker set exist under another externalId"() {
        given:
        def morphology = examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"])
        def wbcDef = markerDef("WBC", "MORPHOLOGY", "tys/ul", null, 4.0, 10.0, 0.1, 500.0)
        def existing = Examination.createFromMcp(
                DEVICE_ID, morphology, "hash-original", "Morfologia", LocalDate.of(2026, 12, 20),
                null, null, null, null, null, null, ExamSource.MCP_IMPORT, "LAB_RESULTS_TABLE",
                null, FIXED_NOW, "rex")
        existing.addResult(LabResult.create(existing, DEVICE_ID, "WBC", "Leukocyty", "MORPHOLOGY",
                new BigDecimal("6.5"), "tys/ul", 4.0, 10.0, null, null, null, null, 1))

        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "hash-new-file") >> Optional.empty()
        examTypeRepository.findById("MORPHOLOGY") >> Optional.of(morphology)
        markerDefs["WBC"] = wbcDef
        duplicateCandidates = [existing]

        when:
        def response = service.recordExam(DEVICE_ID, new RecordExamInput(
                "hash-new-file", "MORPHOLOGY", "Morfologia duplikat", "2026-12-20",
                null, null, null, null, null, null, null, null, null,
                [new ResultInput("WBC", "Leukocyty", 6.5, null, "tys/ul", 4.0, 10.0, null, null)]))

        then: "saves the new exam AND returns possibleDuplicateOf pointing to the existing exam"
        1 * examinationRepository.saveAndFlush(_)
        response.created()
        response.possibleDuplicateOf() == existing.id
    }

    // ==================== IDEMPOTENCY ====================

    def "returns existing examination with created=false when externalId already exists"() {
        given:
        def morphology = examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"])
        def existing = Examination.createFromMcp(
                DEVICE_ID, morphology, "hash-existing", "Morfologia", LocalDate.of(2026, 12, 20),
                "Diagnostyka", null, null, null, null, null, ExamSource.MCP_IMPORT, "LAB_RESULTS_TABLE",
                null, FIXED_NOW, "rex")
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "hash-existing") >> Optional.of(existing)

        when:
        def response = service.recordExam(DEVICE_ID, new RecordExamInput(
                "hash-existing", "MORPHOLOGY", "Morfologia", "2026-12-20",
                "Diagnostyka", null, null, null, null, null, null, null, null, null))

        then:
        !response.created()
        response.id() == existing.id
        0 * examinationRepository.saveAndFlush(_)
    }

    def "recovers cleanly from concurrent DataIntegrityViolationException on duplicate externalId"() {
        given:
        def morphology = examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"])
        def racedExisting = Examination.createFromMcp(
                DEVICE_ID, morphology, "hash-race", "Morfologia", LocalDate.of(2026, 12, 20),
                null, null, null, null, null, null, ExamSource.MCP_IMPORT, "LAB_RESULTS_TABLE",
                null, FIXED_NOW, "rex")
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "hash-race") >>> [
                Optional.empty(),
                Optional.of(racedExisting)
        ]
        examTypeRepository.findById("MORPHOLOGY") >> Optional.of(morphology)
        examinationRepository.saveAndFlush(_) >> { throw new DataIntegrityViolationException("duplicate key") }

        when:
        def response = service.recordExam(DEVICE_ID, new RecordExamInput(
                "hash-race", "MORPHOLOGY", "Morfologia", "2026-12-20",
                null, null, null, null, null, null, null, null, null, null))

        then:
        !response.created()
        response.id() == racedExisting.id
    }

    // ==================== FLAG CALCULATION, ABNORMAL COUNT & DISPLAY TYPE ====================

    def "calculates flags from reference ranges, preserves explicit flags, and computes abnormalCount and resultCount"() {
        given:
        def morphology = examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"])
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "hash-flags") >> Optional.empty()
        examTypeRepository.findById("MORPHOLOGY") >> Optional.of(morphology)
        markerDefs["WBC"] = markerDef("WBC", "MORPHOLOGY", "tys/ul", null, 4.0, 10.0, 0.1, 500.0)
        markerDefs["RBC"] = markerDef("RBC", "MORPHOLOGY", "mln/ul", null, 4.2, 5.5, 0.5, 12.0)
        markerDefs["HGB"] = markerDef("HGB", "MORPHOLOGY", "g/dl", null, 12.0, 18.0, 3.0, 25.0)

        when:
        def response = service.recordExam(DEVICE_ID, new RecordExamInput(
                "hash-flags", "MORPHOLOGY", "Morfologia pełna", "2026-12-20",
                "Lab", null, null, null, null, null, null, null, null,
                [
                        new ResultInput("WBC", "Leukocyty", 12.5, null, "tys/ul", 4.0, 10.0, null, null),
                        new ResultInput("RBC", "Erytrocyty", 3.5, null, "mln/ul", 4.2, 5.5, null, null),
                        new ResultInput("HGB", "Hemoglobina", 14.8, null, "g/dl", 12.0, 18.0, null, null),
                        new ResultInput("OTHER_X", "Test bez normy", 42.0, null, "U/L", null, null, null, null),
                        new ResultInput("OTHER_CAL", "Kalprotektyna", null, "Podwyższona", null, null, null, null, "ABNORMAL")
                ]))

        then:
        1 * examinationRepository.saveAndFlush(_)
        response.created()
        response.resultCount() == 5
        response.abnormalCount() == 3
        response.status() == "ABNORMAL"
        response.displayType() == "LAB_RESULTS_TABLE"
        response.source() == "MCP_IMPORT"
        response.results().find { it.markerCode() == "WBC" }.flag() == "HIGH"
        response.results().find { it.markerCode() == "RBC" }.flag() == "LOW"
        response.results().find { it.markerCode() == "HGB" }.flag() == "NORMAL"
        response.results().find { it.markerCode() == "OTHER_X" }.flag() == "UNKNOWN"
        response.results().find { it.markerCode() == "OTHER_CAL" }.flag() == "ABNORMAL"
    }

    def "sets displayType to DESCRIPTIVE_WITH_IMAGES when reportText is provided without numeric results"() {
        given:
        def colonoscopy = examType("COLONOSCOPY", "ENDOSCOPY", ["GASTROENTEROLOGY"])
        examinationRepository.findByDeviceIdAndExternalIdWithDetails(DEVICE_ID, "hash-col") >> Optional.empty()
        examTypeRepository.findById("COLONOSCOPY") >> Optional.of(colonoscopy)

        when:
        def response = service.recordExam(DEVICE_ID, new RecordExamInput(
                "hash-col", "COLONOSCOPY", "Kolonoskopia", "2026-12-20",
                null, null, null, "Opis badania endoskopowego bez zmian.", "Prawidłowy", null, null, null, null, null))

        then:
        1 * examinationRepository.saveAndFlush(_)
        response.displayType() == "DESCRIPTIVE_WITH_IMAGES"
        response.status() == "COMPLETED"
        response.specialties() == ["GASTROENTEROLOGY"]
        response.conclusionsSource() == "SOURCE_DOCUMENT"
    }

    // ==================== ATTACHMENT DEDUPLICATION & CONFIRMATION ====================

    def "deduplicates attachment request by sha256 within the same examination"() {
        given:
        def morphology = examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"])
        def exam = Examination.createFromMcp(
                DEVICE_ID, morphology, "hash-attach", "Morfologia", LocalDate.of(2026, 12, 20),
                null, null, null, null, null, null, ExamSource.MCP_IMPORT, "LAB_RESULTS_TABLE",
                null, FIXED_NOW, "rex")
        def existingId = UUID.randomUUID()
        def hash = "a" * 64
        def existingAttachment = ExaminationAttachment.createPending(
                existingId, exam, DEVICE_ID, "report.pdf", "application/pdf", 1234L,
                "GCS", "medical-exams/MORPHOLOGY/2026/${exam.id}/${existingId}_report.pdf", hash, true, FIXED_NOW)
        examinationRepository.findByDeviceIdAndIdWithDetails(DEVICE_ID, exam.id) >> Optional.of(exam)
        attachmentRepository.findByExaminationIdAndSha256(exam.id, hash) >> Optional.of(existingAttachment)

        when:
        def result = service.requestAttachmentUpload(DEVICE_ID, new RequestAttachmentUploadInput(
                exam.id.toString(), "report.pdf", "application/pdf", 1234L, hash.toUpperCase(), null))

        then:
        result.alreadyExists()
        result.uploadUrl() == null
        result.attachmentId() == existingId
        result.objectPath() == existingAttachment.storageKey
        0 * fileStorageService.generateUploadUrl(*_)
        0 * examinationRepository.save(_)
    }

    def "confirmAttachmentUpload verifies object size and sha256 and backfills exam sourceFileSha256"() {
        given:
        def morphology = examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"])
        def exam = Examination.createFromMcp(
                DEVICE_ID, morphology, "hash-confirm", "Morfologia", LocalDate.of(2026, 12, 20),
                null, null, null, null, null, null, ExamSource.MCP_IMPORT, "LAB_RESULTS_TABLE",
                null, FIXED_NOW, "rex")
        def attId = UUID.randomUUID()
        def expectedHash = "b" * 64
        def key = "medical-exams/MORPHOLOGY/2026/${exam.id}/${attId}_report.pdf"
        def pending = ExaminationAttachment.createPending(
                attId, exam, DEVICE_ID, "report.pdf", "application/pdf", 2048L,
                "GCS", key, expectedHash, true, FIXED_NOW)
        attachmentRepository.findByIdAndDeviceId(attId, DEVICE_ID) >> Optional.of(pending)
        fileStorageService.verifyUploadedObject(key, 2048L) >> Optional.of(
                new StoredObjectVerification(2048L, expectedHash, "application/pdf"))
        fileStorageService.generateDownloadUrl(key) >> "https://storage.googleapis.com/signed-download"

        when:
        def confirmed = service.confirmAttachmentUpload(DEVICE_ID, attId.toString())

        then:
        1 * attachmentRepository.save(pending)
        pending.isReady()
        exam.sourceFileSha256 == expectedHash
        confirmed.confirmed()
        confirmed.status() == "READY"
        confirmed.publicUrl() == "https://storage.googleapis.com/signed-download"
    }

    def "PendingAttachmentCleanupScheduler deletes pending attachments older than 24 hours"() {
        given:
        def morphology = examType("MORPHOLOGY", "LAB_RESULTS_TABLE", ["HEMATOLOGY"])
        def exam = Examination.createFromMcp(
                DEVICE_ID, morphology, "hash-cleanup", "Morfologia", LocalDate.of(2026, 12, 20),
                null, null, null, null, null, null, ExamSource.MCP_IMPORT, "LAB_RESULTS_TABLE",
                null, FIXED_NOW, "rex")
        def staleId = UUID.randomUUID()
        def staleKey = "medical-exams/MORPHOLOGY/2026/${exam.id}/${staleId}_stale.pdf"
        def stale = ExaminationAttachment.createPending(
                staleId, exam, DEVICE_ID, "stale.pdf", "application/pdf", 100L,
                "GCS", staleKey, "c" * 64, true, FIXED_NOW.minus(Duration.ofHours(25)))
        def expectedCutoff = FIXED_NOW.minus(Duration.ofHours(24))
        attachmentRepository.findByUploadStatusAndCreatedAtBefore(AttachmentUploadStatus.PENDING, expectedCutoff) >> [stale]
        def scheduler = new PendingAttachmentCleanupScheduler(attachmentRepository, fileStorageService, FIXED_CLOCK)

        when:
        int count = scheduler.cleanupExpiredPendingAttachments()

        then:
        count == 1
        1 * fileStorageService.delete(staleKey)
        1 * attachmentRepository.deleteAll([stale])
    }
}
