package com.healthassistant.medicalexams;

import com.healthassistant.config.AppProperties;
import com.healthassistant.medicalexams.MedicalExamMcpService.ExportInput;
import com.healthassistant.medicalexams.MedicalExamMcpService.RecordExamInput;
import com.healthassistant.medicalexams.MedicalExamMcpService.RequestAttachmentUploadInput;
import com.healthassistant.medicalexams.MedicalExamMcpService.ResultInput;
import com.healthassistant.medicalexams.MedicalExamMcpService.UpdateExamInput;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Supplier;

/**
 * MCP surface for medical examination imports, attachment uploads, updates, deletions, and raw data exports.
 * Write tool names start with non-read prefixes (record/request/confirm/delete/update) so McpReadOnlyPolicy blocks
 * them for read-only API keys, while exportMedicalData uses the read-only export prefix.
 */
@Component
@Slf4j
class MedicalExamMcpTools {

    private static final String TOOL_CONTEXT_DEVICE_ID = "deviceId";

    private final MedicalExamMcpService mcpService;
    private final AppProperties appProperties;

    MedicalExamMcpTools(@Lazy MedicalExamMcpService mcpService, AppProperties appProperties) {
        this.mcpService = mcpService;
        this.appProperties = appProperties;
    }

    @Tool(name = "recordMedicalExam",
          description = "Creates a medical examination with optional lab results in a single idempotent call. "
                  + "Repeating the call with the same externalId returns the existing examination with created=false. "
                  + "Validates marker units against the marker dictionary, converts to canonical units while preserving "
                  + "originalValueNumeric/originalUnit/conversionApplied, enforces physiological plausibility bounds, "
                  + "and warns via possibleDuplicateOf when an exam with the same examTypeCode, date, and marker set already exists. "
                  + "Custom markers not in the dictionary must use the OTHER_<name> prefix. "
                  + "Max 200 results per call and max 100,000 characters in reportText.")
    Object recordMedicalExam(
            @ToolParam(description = "Required unique client idempotency key, e.g. SHA-256 hash of the source file")
            String externalId,
            @ToolParam(description = "Required exam type code from getAvailableExamTypes, e.g. MORPHOLOGY, COLONOSCOPY, OTHER")
            String examTypeCode,
            @ToolParam(description = "Required examination title, e.g. 'Morfologia krwi (pełna)'")
            String title,
            @ToolParam(description = "Required examination date in YYYY-MM-DD format (not in the future)")
            String date,
            @ToolParam(required = false, description = "Optional laboratory or clinic name")
            String laboratory,
            @ToolParam(required = false, description = "Optional ordering doctor name")
            String orderingDoctor,
            @ToolParam(required = false, description = "Optional medical specialties; inherited from exam type if empty")
            List<String> specialties,
            @ToolParam(required = false, description = "Optional full text report (e.g. radiology or endoscopy), max 100,000 chars")
            String reportText,
            @ToolParam(required = false, description = "Optional conclusions verbatim from source document; do not invent")
            String conclusions,
            @ToolParam(required = false, description = "Optional additional notes")
            String notes,
            @ToolParam(required = false, description = "Optional source: MCP_IMPORT (default), UI_AI_PARSE, MANUAL, DEVICE_SYNC, LAB_XML, UNKNOWN")
            String source,
            @ToolParam(required = false, description = "Optional 64-char hex SHA-256 of the source file for provenance")
            String sourceFileSha256,
            @ToolParam(required = false, description = "Optional actor/client identifier recording the exam (default 'mcp')")
            String importedBy,
            @ToolParam(required = false, description = "Optional list of lab results, max 200 items")
            List<ResultItem> results,
            ToolContext toolContext) {
        var deviceId = resolveDeviceId(toolContext);
        var mappedResults = results == null ? null : results.stream()
                .map(item -> item == null ? null : item.toInput())
                .toList();
        var input = new RecordExamInput(
                externalId, examTypeCode, title, date, laboratory, orderingDoctor,
                specialties, reportText, conclusions, notes, source,
                sourceFileSha256, importedBy, mappedResults);
        return run("recordMedicalExam", () -> mcpService.recordExam(deviceId, input));
    }

    @Tool(name = "exportMedicalData",
          description = "Exports full raw medical examinations with all lab results, provenance, and attachments "
                  + "paginated by date (newest first) without truncating exam data. "
                  + "Use nextCursor from the response to fetch subsequent pages. "
                  + "Legacy AI-generated conclusions are redacted (conclusions=null, conclusionsSource='AI_GENERATED').")
    Object exportMedicalData(
            @ToolParam(required = false, description = "Optional start date inclusive (YYYY-MM-DD)")
            String fromDate,
            @ToolParam(required = false, description = "Optional end date inclusive (YYYY-MM-DD)")
            String toDate,
            @ToolParam(required = false, description = "Optional source filter: MCP_IMPORT, UI_AI_PARSE, MANUAL, DEVICE_SYNC, LAB_XML, UNKNOWN")
            String source,
            @ToolParam(required = false, description = "Optional examTypeCode filter, e.g. MORPHOLOGY")
            String examType,
            @ToolParam(required = false, description = "Optional pagination cursor from previous response's nextCursor")
            String cursor,
            @ToolParam(required = false, description = "Optional page size (1-100, default 25)")
            Object limit,
            ToolContext toolContext) {
        var deviceId = resolveDeviceId(toolContext);
        var input = new ExportInput(fromDate, toDate, source, examType, cursor, limit);
        return run("exportMedicalData", () -> mcpService.exportMedicalData(deviceId, input));
    }

    @Tool(name = "requestMedicalExamAttachmentUpload",
          description = "Requests a time-limited (15 min) signed HTTP PUT URL to upload a source attachment file "
                  + "(PDF, JPG, PNG, XML, HTML; max 50 MB) directly to Google Cloud Storage. "
                  + "Deduplicates by sha256 within the examination: if an attachment with the same hash already exists, "
                  + "returns alreadyExists=true with uploadUrl=null. "
                  + "Creates the attachment in PENDING state; call confirmMedicalExamAttachmentUpload after uploading.")
    Object requestMedicalExamAttachmentUpload(
            @ToolParam(description = "Required UUID of the examination returned by recordMedicalExam")
            String examId,
            @ToolParam(description = "Required original filename, e.g. 'wyniki_morfologia.pdf'")
            String filename,
            @ToolParam(description = "Required MIME type: application/pdf, image/jpeg, image/png, application/xml, text/xml, or text/html")
            String contentType,
            @ToolParam(description = "Required exact file size in bytes (max 52428800 / 50 MB)")
            Object fileSizeBytes,
            @ToolParam(description = "Required 64-char hex SHA-256 checksum of the file for verification and deduplication")
            String sha256,
            @ToolParam(required = false, description = "Optional flag marking primary attachment; defaults to true for the first attachment")
            Boolean isPrimary,
            ToolContext toolContext) {
        var deviceId = resolveDeviceId(toolContext);
        var input = new RequestAttachmentUploadInput(examId, filename, contentType, fileSizeBytes, sha256, isPrimary);
        return run("requestMedicalExamAttachmentUpload", () -> mcpService.requestAttachmentUpload(deviceId, input));
    }

    @Tool(name = "confirmMedicalExamAttachmentUpload",
          description = "Confirms a previously requested medical exam attachment upload after the file has been uploaded "
                  + "to the signed PUT uploadUrl. Verifies that the object exists in storage and that its size and SHA-256 "
                  + "hash match, then marks the attachment READY so it becomes visible in getMedicalExamDetail.")
    Object confirmMedicalExamAttachmentUpload(
            @ToolParam(description = "Required attachment UUID returned by requestMedicalExamAttachmentUpload")
            String attachmentId,
            ToolContext toolContext) {
        var deviceId = resolveDeviceId(toolContext);
        return run("confirmMedicalExamAttachmentUpload",
                () -> mcpService.confirmAttachmentUpload(deviceId, attachmentId));
    }

    @Tool(name = "deleteMedicalExam",
          description = "Deletes a medical examination along with all its lab results and stored attachments (including GCS objects). "
                  + "Returns deleted=true and examId. Fails with an error if the examId does not exist.")
    Object deleteMedicalExam(
            @ToolParam(description = "Required UUID of the examination to delete")
            String examId,
            ToolContext toolContext) {
        var deviceId = resolveDeviceId(toolContext);
        return run("deleteMedicalExam", () -> mcpService.deleteExam(deviceId, examId));
    }

    @Tool(name = "updateMedicalExam",
          description = "Updates descriptive fields of an existing medical examination (title, date, laboratory, "
                  + "orderingDoctor, notes, summary, reportText, conclusions, recommendations). "
                  + "Only provided non-null fields are updated; omitted fields stay unchanged.")
    Object updateMedicalExam(
            @ToolParam(description = "Required UUID of the examination to update")
            String examId,
            @ToolParam(required = false, description = "Optional updated examination title")
            String title,
            @ToolParam(required = false, description = "Optional updated date in YYYY-MM-DD format (not in the future)")
            String date,
            @ToolParam(required = false, description = "Optional updated laboratory name")
            String laboratory,
            @ToolParam(required = false, description = "Optional updated ordering doctor name")
            String orderingDoctor,
            @ToolParam(required = false, description = "Optional updated notes")
            String notes,
            @ToolParam(required = false, description = "Optional updated summary")
            String summary,
            @ToolParam(required = false, description = "Optional updated report text, max 100,000 chars")
            String reportText,
            @ToolParam(required = false, description = "Optional updated conclusions")
            String conclusions,
            @ToolParam(required = false, description = "Optional updated recommendations")
            String recommendations,
            ToolContext toolContext) {
        var deviceId = resolveDeviceId(toolContext);
        var input = new UpdateExamInput(
                examId, title, date, laboratory, orderingDoctor,
                notes, summary, reportText, conclusions, recommendations);
        return run("updateMedicalExam", () -> mcpService.updateExam(deviceId, input));
    }

    private String resolveDeviceId(ToolContext toolContext) {
        if (toolContext != null && toolContext.getContext() != null) {
            var id = toolContext.getContext().get(TOOL_CONTEXT_DEVICE_ID);
            if (id instanceof String s && !s.isBlank()) {
                return s;
            }
        }
        return appProperties.getApiKey().getDeviceId();
    }

    /** Never log medical contents, exception messages containing payloads, or result values. */
    private static Object run(String toolName, Supplier<Object> action) {
        try {
            return action.get();
        } catch (MedicalExamValidationException e) {
            log.info("Medical exam MCP tool {} rejected invalid input", toolName);
            return new ToolError(e.getMessage());
        } catch (ExaminationNotFoundException | AttachmentNotFoundException e) {
            log.info("Medical exam MCP tool {} target not found", toolName);
            return new ToolError(e.getMessage());
        } catch (RuntimeException e) {
            var origin = e.getStackTrace().length == 0 ? "unknown" : e.getStackTrace()[0].toString();
            log.error("Medical exam MCP tool {} failed: {} at {}", toolName, e.getClass().getName(), origin);
            return new ToolError("Internal error while processing medical exam request. The call can be repeated.");
        }
    }

    record ToolError(String error) {
    }

    record ResultItem(
            @ToolParam(description = "Required marker code, e.g. WBC, CRP, CALPROTECTIN, or OTHER_<name>")
            String markerCode,
            @ToolParam(description = "Required marker name from source document")
            String markerName,
            @ToolParam(required = false, description = "Optional numeric value (either valueNumeric or valueText is required)")
            Object valueNumeric,
            @ToolParam(required = false, description = "Optional descriptive/text value")
            String valueText,
            @ToolParam(required = false, description = "Optional unit from source document")
            String unit,
            @ToolParam(required = false, description = "Optional lower bound of reference range")
            Object refRangeLow,
            @ToolParam(required = false, description = "Optional upper bound of reference range")
            Object refRangeHigh,
            @ToolParam(required = false, description = "Optional textual reference range")
            String refRangeText,
            @ToolParam(required = false, description = "Optional flag: NORMAL, HIGH, LOW, ABNORMAL, or UNKNOWN; calculated from reference range if omitted")
            String flag) {

        ResultInput toInput() {
            return new ResultInput(
                    markerCode, markerName, valueNumeric, valueText, unit,
                    refRangeLow, refRangeHigh, refRangeText, flag);
        }
    }
}
