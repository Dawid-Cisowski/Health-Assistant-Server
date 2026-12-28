package com.healthassistant.medicalexams

import com.healthassistant.medicalexams.api.ExamSource
import spock.lang.Specification
import spock.lang.Title

import java.math.BigDecimal
import java.time.LocalDate

@Title("MedicalExamMcpInput - domain validation and parsing for MCP medical exam inputs")
class MedicalExamMcpInputSpec extends Specification {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 28)

    def "requiredText trims valid input and rejects blank or overlong values"() {
        expect:
        MedicalExamMcpInput.requiredText("title", "  Morfologia krwi  ", 500) == "Morfologia krwi"

        when:
        MedicalExamMcpInput.requiredText("title", "   ", 500)

        then:
        thrown(MedicalExamValidationException)

        when:
        MedicalExamMcpInput.requiredText("title", "a" * 501, 500)

        then:
        thrown(MedicalExamValidationException)
    }

    def "optionalLongText enforces 100,000 char limit for reportText"() {
        expect:
        MedicalExamMcpInput.optionalLongText("reportText", "x" * 100_000, MedicalExamMcpInput.MAX_REPORT_TEXT_LENGTH).length() == 100_000
        MedicalExamMcpInput.optionalLongText("reportText", "   ", MedicalExamMcpInput.MAX_REPORT_TEXT_LENGTH) == null

        when:
        MedicalExamMcpInput.optionalLongText("reportText", "x" * 100_001, MedicalExamMcpInput.MAX_REPORT_TEXT_LENGTH)

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("100000")
    }

    def "requiredPastOrPresentDate accepts today and past dates, rejects future and malformed dates"() {
        expect:
        MedicalExamMcpInput.requiredPastOrPresentDate("date", "2026-12-28", TODAY) == TODAY
        MedicalExamMcpInput.requiredPastOrPresentDate("date", "2020-05-15", TODAY) == LocalDate.of(2020, 5, 15)

        when: "future date is passed"
        MedicalExamMcpInput.requiredPastOrPresentDate("date", "2026-12-29", TODAY)

        then:
        def futureEx = thrown(MedicalExamValidationException)
        futureEx.message.contains("future")

        when: "malformed date is passed"
        MedicalExamMcpInput.requiredPastOrPresentDate("date", "28-12-2026", TODAY)

        then:
        thrown(MedicalExamValidationException)

        when: "date before 1900 is passed"
        MedicalExamMcpInput.requiredPastOrPresentDate("date", "1899-12-31", TODAY)

        then:
        thrown(MedicalExamValidationException)
    }

    def "parseSource defaults to MCP_IMPORT and rejects unknown sources"() {
        expect:
        MedicalExamMcpInput.parseSource(null) == ExamSource.MCP_IMPORT
        MedicalExamMcpInput.parseSource("  ") == ExamSource.MCP_IMPORT
        MedicalExamMcpInput.parseSource("mcp_import") == ExamSource.MCP_IMPORT
        MedicalExamMcpInput.parseSource("MANUAL") == ExamSource.MANUAL

        when:
        MedicalExamMcpInput.parseSource("INVALID_SOURCE")

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("MCP_IMPORT")
    }

    def "optionalFlag parses valid flags including ABNORMAL and rejects unknown values"() {
        expect:
        MedicalExamMcpInput.optionalFlag("flag", null) == null
        MedicalExamMcpInput.optionalFlag("flag", "") == null
        MedicalExamMcpInput.optionalFlag("flag", "normal") == ResultFlag.NORMAL
        MedicalExamMcpInput.optionalFlag("flag", "HIGH") == ResultFlag.HIGH
        MedicalExamMcpInput.optionalFlag("flag", "LOW") == ResultFlag.LOW
        MedicalExamMcpInput.optionalFlag("flag", "ABNORMAL") == ResultFlag.ABNORMAL
        MedicalExamMcpInput.optionalFlag("flag", "UNKNOWN") == ResultFlag.UNKNOWN

        when:
        MedicalExamMcpInput.optionalFlag("flag", "BAD_FLAG")

        then:
        thrown(MedicalExamValidationException)
    }

    def "optionalDecimal parses numbers and numeric strings, rejects invalid values"() {
        expect:
        MedicalExamMcpInput.optionalDecimal("valueNumeric", null) == null
        MedicalExamMcpInput.optionalDecimal("valueNumeric", 6.5) == new BigDecimal("6.5")
        MedicalExamMcpInput.optionalDecimal("valueNumeric", "12.345") == new BigDecimal("12.345")

        when:
        MedicalExamMcpInput.optionalDecimal("valueNumeric", "not-a-number")

        then:
        thrown(MedicalExamValidationException)
    }

    def "requiredFileSizeBytes enforces 1 byte to 50 MB range"() {
        expect:
        MedicalExamMcpInput.requiredFileSizeBytes(1) == 1L
        MedicalExamMcpInput.requiredFileSizeBytes(50L * 1024L * 1024L) == 52_428_800L

        when: "zero size"
        MedicalExamMcpInput.requiredFileSizeBytes(0)

        then:
        thrown(MedicalExamValidationException)

        when: "exceeds 50 MB"
        MedicalExamMcpInput.requiredFileSizeBytes(50L * 1024L * 1024L + 1L)

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("50 MB")
    }

    def "requiredUploadContentType allows PDF, JPG, PNG, XML, HTML and rejects other types"() {
        expect:
        MedicalExamMcpInput.requiredUploadContentType(input) == expected

        where:
        input                        || expected
        "application/pdf"            || "application/pdf"
        "IMAGE/JPEG"                 || "image/jpeg"
        "image/png"                  || "image/png"
        "application/xml; charset=utf-8" || "application/xml"
        "text/xml"                   || "text/xml"
        "text/html"                  || "text/html"
    }

    def "requiredUploadContentType rejects disallowed MIME types: #badType"() {
        when:
        MedicalExamMcpInput.requiredUploadContentType(badType)

        then:
        thrown(MedicalExamValidationException)

        where:
        badType << ["video/mp4", "application/octet-stream", "application/zip", "image/webp", ""]
    }

    def "requiredFilename blocks path traversal"() {
        expect:
        MedicalExamMcpInput.requiredFilename("wyniki_2026.pdf") == "wyniki_2026.pdf"

        when:
        MedicalExamMcpInput.requiredFilename(badName)

        then:
        thrown(MedicalExamValidationException)

        where:
        badName << ["../secret.pdf", "dir/file.pdf", "dir\\file.pdf", "bad\0name.pdf"]
    }

    def "requiredSha256 validates 64 hex chars and normalizes lowercase"() {
        given:
        def upperHash = "A" * 64

        expect:
        MedicalExamMcpInput.requiredSha256(upperHash) == "a" * 64

        when:
        MedicalExamMcpInput.requiredSha256(invalidHash)

        then:
        thrown(MedicalExamValidationException)

        where:
        invalidHash << ["", "abc123", "z" * 64, "a" * 63, "a" * 65]
    }
}
