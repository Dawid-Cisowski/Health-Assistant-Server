package com.healthassistant.medicalexams;

import com.healthassistant.medicalexams.api.ExamSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Domain parser and validator for raw MCP tool inputs in the medical exams module.
 * All validation errors are reported via {@link MedicalExamValidationException}.
 */
final class MedicalExamMcpInput {

    static final int MAX_RESULTS = 200;
    static final int MAX_REPORT_TEXT_LENGTH = 100_000;
    static final int MAX_EXTERNAL_ID_LENGTH = 255;
    static final int MAX_TITLE_LENGTH = 500;
    static final int MAX_SHORT_TEXT_LENGTH = 255;
    static final int MAX_MARKER_CODE_LENGTH = 100;
    static final int MAX_UNIT_LENGTH = 50;
    static final int MAX_VALUE_TEXT_LENGTH = 500;
    static final int MAX_FILENAME_LENGTH = 500;
    static final long MAX_ATTACHMENT_SIZE_BYTES = 50L * 1024L * 1024L;

    static final Set<String> ALLOWED_UPLOAD_CONTENT_TYPES = Set.of(
            "application/pdf",
            "image/jpeg",
            "image/png",
            "application/xml",
            "text/xml",
            "text/html"
    );

    private static final BigDecimal MAX_DECIMAL_VALUE = new BigDecimal("99999999.9999");
    private static final int DECIMAL_SCALE = 4;
    private static final int MAX_NUMBER_TEXT_LENGTH = 30;
    private static final LocalDate MIN_EXAM_DATE = LocalDate.of(1900, 1, 1);
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");

    private MedicalExamMcpInput() {
    }

    static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    static String requiredText(String field, String value, int maxLength) {
        if (isBlank(value)) {
            throw new MedicalExamValidationException(field + " is required");
        }
        var trimmed = value.strip();
        if (trimmed.length() > maxLength) {
            throw new MedicalExamValidationException(field + " exceeds maximum length of " + maxLength + " characters");
        }
        return trimmed;
    }

    static String optionalText(String field, String value, int maxLength) {
        if (value == null) {
            return null;
        }
        var trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw new MedicalExamValidationException(field + " exceeds maximum length of " + maxLength + " characters");
        }
        return trimmed;
    }

    static String optionalLongText(String field, String value, int maxLength) {
        if (value == null) {
            return null;
        }
        if (value.isBlank()) {
            return null;
        }
        if (value.length() > maxLength) {
            throw new MedicalExamValidationException(field + " exceeds maximum length of " + maxLength + " characters");
        }
        return value;
    }

    static LocalDate requiredPastOrPresentDate(String field, String value, LocalDate today) {
        if (isBlank(value)) {
            throw new MedicalExamValidationException(field + " is required (YYYY-MM-DD)");
        }
        LocalDate parsed;
        try {
            parsed = LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw new MedicalExamValidationException(
                    "Invalid " + field + ": expected ISO-8601 date in YYYY-MM-DD format", e);
        }
        if (parsed.isAfter(today)) {
            throw new MedicalExamValidationException(field + " cannot be in the future (today is " + today + ")");
        }
        if (parsed.isBefore(MIN_EXAM_DATE)) {
            throw new MedicalExamValidationException(field + " is out of range, earliest accepted date is " + MIN_EXAM_DATE);
        }
        return parsed;
    }

    static LocalDate optionalPastOrPresentDate(String field, String value, LocalDate today) {
        return isBlank(value) ? null : requiredPastOrPresentDate(field, value, today);
    }

    static UUID requiredUuid(String field, String value) {
        if (isBlank(value)) {
            throw new MedicalExamValidationException(field + " is required and must be a valid UUID");
        }
        try {
            return UUID.fromString(value.strip());
        } catch (IllegalArgumentException e) {
            throw new MedicalExamValidationException("Invalid " + field + ": must be a valid UUID", e);
        }
    }

    static List<String> optionalSpecialties(List<String> specialties) {
        if (specialties == null || specialties.isEmpty()) {
            return List.of();
        }
        var cleaned = new LinkedHashSet<String>();
        for (var specialty : specialties) {
            if (!isBlank(specialty)) {
                var trimmed = specialty.strip();
                if (trimmed.length() > MAX_SHORT_TEXT_LENGTH) {
                    throw new MedicalExamValidationException("specialty value is too long");
                }
                cleaned.add(trimmed);
            }
        }
        return List.copyOf(cleaned);
    }

    static ExamSource parseSource(String value) {
        if (isBlank(value)) {
            return ExamSource.MCP_IMPORT;
        }
        return parseOptionalSource(value);
    }

    static ExamSource parseOptionalSource(String value) {
        if (isBlank(value)) {
            return null;
        }
        return ExamSource.parse(value)
                .orElseThrow(() -> new MedicalExamValidationException(
                        "Invalid source '" + value.strip() + "'. Allowed values: "
                                + String.join(", ", Arrays.stream(ExamSource.values()).map(Enum::name).toList())));
    }

    static ResultFlag optionalFlag(String field, String value) {
        if (isBlank(value)) {
            return null;
        }
        var normalized = value.strip().toUpperCase(Locale.ROOT);
        return Arrays.stream(ResultFlag.values())
                .filter(f -> f.name().equals(normalized))
                .findFirst()
                .orElseThrow(() -> new MedicalExamValidationException(
                        "Invalid " + field + " '" + normalized
                                + "'. Allowed values: NORMAL, HIGH, LOW, ABNORMAL, UNKNOWN"));
    }

    static BigDecimal optionalDecimal(String field, Object value) {
        if (value == null) {
            return null;
        }
        var text = value.toString().strip();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > MAX_NUMBER_TEXT_LENGTH) {
            throw new MedicalExamValidationException(field + " is not a valid number");
        }
        try {
            var parsed = new BigDecimal(text);
            if (parsed.abs().compareTo(MAX_DECIMAL_VALUE) > 0) {
                throw new MedicalExamValidationException(
                        field + " is out of range (max " + MAX_DECIMAL_VALUE.toPlainString() + ")");
            }
            if (parsed.scale() > MAX_NUMBER_TEXT_LENGTH) {
                throw new MedicalExamValidationException(field + " has unsupported precision");
            }
            return parsed.setScale(DECIMAL_SCALE, RoundingMode.HALF_UP).stripTrailingZeros();
        } catch (NumberFormatException e) {
            throw new MedicalExamValidationException(field + " must be a valid number", e);
        }
    }

    static long requiredFileSizeBytes(Object value) {
        if (value == null) {
            throw new MedicalExamValidationException("fileSizeBytes is required");
        }
        long size;
        if (value instanceof Integer i) {
            size = i.longValue();
        } else if (value instanceof Long l) {
            size = l;
        } else {
            var text = value.toString().strip();
            if (text.isEmpty() || text.length() > MAX_NUMBER_TEXT_LENGTH) {
                throw new MedicalExamValidationException("fileSizeBytes must be a positive integer");
            }
            try {
                var decimal = new BigDecimal(text);
                size = decimal.longValueExact();
            } catch (NumberFormatException | ArithmeticException e) {
                throw new MedicalExamValidationException("fileSizeBytes must be a positive integer", e);
            }
        }
        if (size <= 0) {
            throw new MedicalExamValidationException("fileSizeBytes must be positive");
        }
        if (size > MAX_ATTACHMENT_SIZE_BYTES) {
            throw new MedicalExamValidationException(
                    "fileSizeBytes exceeds maximum limit of 50 MB (" + MAX_ATTACHMENT_SIZE_BYTES + " bytes)");
        }
        return size;
    }

    static String requiredFilename(String value) {
        var trimmed = requiredText("filename", value, MAX_FILENAME_LENGTH);
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")
                || trimmed.chars().anyMatch(ch -> ch < 32 || ch == 127)) {
            throw new MedicalExamValidationException("filename contains invalid path characters");
        }
        return trimmed;
    }

    static String requiredUploadContentType(String value) {
        if (isBlank(value)) {
            throw new MedicalExamValidationException("contentType is required");
        }
        var normalized = value.strip().toLowerCase(Locale.ROOT);
        int semicolon = normalized.indexOf(';');
        if (semicolon >= 0) {
            normalized = normalized.substring(0, semicolon).strip();
        }
        if (!ALLOWED_UPLOAD_CONTENT_TYPES.contains(normalized)) {
            throw new MedicalExamValidationException(
                    "Unsupported contentType '" + normalized + "'. Allowed types: "
                            + String.join(", ", ALLOWED_UPLOAD_CONTENT_TYPES.stream().sorted().toList()));
        }
        return normalized;
    }

    static String requiredSha256(String value) {
        if (isBlank(value)) {
            throw new MedicalExamValidationException("sha256 is required");
        }
        var trimmed = value.strip();
        if (!SHA256_PATTERN.matcher(trimmed).matches()) {
            throw new MedicalExamValidationException("sha256 must be a 64-character hexadecimal string");
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    static String optionalSha256(String field, String value) {
        if (isBlank(value)) {
            return null;
        }
        var trimmed = value.strip();
        if (!SHA256_PATTERN.matcher(trimmed).matches()) {
            throw new MedicalExamValidationException(field + " must be a 64-character hexadecimal string");
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    static LocalDate optionalDate(String field, String value) {
        if (isBlank(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw new MedicalExamValidationException(
                    "Invalid " + field + ": expected ISO-8601 date in YYYY-MM-DD format", e);
        }
    }

    static int optionalExportLimit(Object value, int defaultLimit, int maxLimit) {
        if (value == null) {
            return defaultLimit;
        }
        int limit;
        if (value instanceof Integer i) {
            limit = i;
        } else {
            var text = value.toString().strip();
            if (text.isEmpty()) {
                return defaultLimit;
            }
            try {
                limit = Integer.parseInt(text);
            } catch (NumberFormatException e) {
                throw new MedicalExamValidationException("limit must be an integer between 1 and " + maxLimit, e);
            }
        }
        if (limit < 1 || limit > maxLimit) {
            throw new MedicalExamValidationException("limit must be between 1 and " + maxLimit);
        }
        return limit;
    }

    static ExportCursor parseExportCursor(String cursor) {
        if (isBlank(cursor)) {
            return null;
        }
        var parts = cursor.strip().split("\\|", -1);
        if (parts.length != 2) {
            throw new MedicalExamValidationException("Invalid cursor format. Use nextCursor returned by previous exportMedicalData call.");
        }
        try {
            var date = LocalDate.parse(parts[0]);
            var id = UUID.fromString(parts[1]);
            return new ExportCursor(date, id);
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new MedicalExamValidationException("Invalid cursor format. Use nextCursor returned by previous exportMedicalData call.", e);
        }
    }

    record ExportCursor(LocalDate date, UUID id) {
        String encode() {
            return date.toString() + "|" + id.toString();
        }
    }
}
