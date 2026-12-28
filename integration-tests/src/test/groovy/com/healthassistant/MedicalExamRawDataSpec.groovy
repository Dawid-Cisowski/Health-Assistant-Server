package com.healthassistant

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import io.restassured.RestAssured
import io.restassured.response.Response
import spock.lang.Title

import java.time.LocalDate

@Title("Feature: Medical Exams Raw Data System of Record (Etapy 2-4)")
class MedicalExamRawDataSpec extends BaseIntegrationSpec {

    private static final String MCP_DEVICE_ID = "test-api-key"

    private String sessionId

    def setup() {
        jdbcTemplate.update("DELETE FROM examinations WHERE device_id = ?", MCP_DEVICE_ID)
        jdbcTemplate.update("DELETE FROM health_pillar_ai_summaries WHERE device_id = ?", MCP_DEVICE_ID)
        TestChatModelConfiguration.resetCallCount()
        sessionId = null
    }

    private Response mcpPost(String token, String session, Object body, String path = "/mcp") {
        def request = RestAssured.given()
                .header("Authorization", "Bearer ${token}")
                .header("Accept", "application/json, text/event-stream")
                .contentType("application/json; charset=UTF-8")
                .body(JsonOutput.toJson(body).getBytes("UTF-8"))
        if (session != null) {
            request.header("Mcp-Session-Id", session)
        }
        return request.post(path).then().extract().response()
    }

    private String openSession(String token) {
        def response = mcpPost(token, null, [jsonrpc: "2.0", id: 0, method: "initialize", params: [
                protocolVersion: "2025-03-26", capabilities: [:], clientInfo: [name: "raw-data-spec", version: "1"]]])
        assert response.statusCode() == 200
        def session = response.header("Mcp-Session-Id")
        assert mcpPost(token, session, [jsonrpc: "2.0", method: "notifications/initialized"]).statusCode() in [200, 202]
        return session
    }

    private static Map jsonRpc(Response response) {
        assert response.statusCode() == 200
        def body = new String(response.asByteArray(), "UTF-8")
        def json = body.startsWith("{") ? body
                : body.readLines().findAll { it.startsWith("data:") }.last().substring("data:".length())
        return new JsonSlurper().parseText(json) as Map
    }

    private def callTool(String name, Map arguments = [:], String token = TEST_API_KEY) {
        def sess = token == TEST_API_KEY ? (sessionId = sessionId ?: openSession(token)) : openSession(token)
        def message = jsonRpc(mcpPost(token, sess,
                [jsonrpc: "2.0", id: 2, method: "tools/call", params: [name: name, arguments: arguments]]))
        assert message.error == null
        return new JsonSlurper().parseText(message.result.content[0].text as String)
    }

    // ==================== ETAP 2: PROVENANCE, UNITS, PLAUSIBILITY, SOFT DUPLICATES ====================

    def "Etap 2: records provenance, converts canonical units with original preserved, and rejects bad units or implausible values"() {
        given:
        def sha = "a" * 64
        def examDate = LocalDate.now().minusDays(4).toString()

        when: "recording lipid panel in mmol/L via MCP with provenance"
        def recorded = callTool("recordMedicalExam", [
                externalId: "etap2-lipid-001",
                examTypeCode: "LIPID_PANEL",
                title: "Lipidogram mmol/L",
                date: examDate,
                source: "MCP_IMPORT",
                sourceFileSha256: sha,
                importedBy: "rex",
                results: [
                        [markerCode: "CHOL", markerName: "Cholesterol całkowity", valueNumeric: 5.5, unit: "mmol/L", refRangeHigh: 5.2],
                        [markerCode: "LDL", markerName: "Cholesterol LDL", valueNumeric: 4.16, unit: "mmol/L", refRangeHigh: 3.36],
                        [markerCode: "OTHER_CUSTOM_TEST", markerName: "Własny marker", valueNumeric: 12.0, unit: "arb/L", flag: "NORMAL"]
                ]
        ])

        then: "provenance and converted canonical values with originals are persisted"
        recorded.error == null
        recorded.created == true
        recorded.source == "MCP_IMPORT"
        recorded.externalId == "etap2-lipid-001"
        recorded.sourceFileSha256 == sha
        recorded.importedBy == "rex"
        recorded.importedAt != null
        recorded.possibleDuplicateOf == null

        def chol = recorded.results.find { it.markerCode == "CHOL" }
        chol.unit == "mg/dL"
        chol.originalUnit == "mmol/L"
        chol.originalValueNumeric == 5.5
        chol.conversionApplied == true
        (chol.valueNumeric as BigDecimal) >= 212.0 && (chol.valueNumeric as BigDecimal) <= 213.0
        chol.flag == "HIGH"

        when: "submitting unsupported unit for CHOL"
        def badUnit = callTool("recordMedicalExam", [
                externalId: "etap2-bad-unit",
                examTypeCode: "LIPID_PANEL",
                title: "Zła jednostka",
                date: examDate,
                results: [[markerCode: "CHOL", markerName: "Cholesterol", valueNumeric: 5.0, unit: "kg/L"]]
        ])

        and: "submitting physiologically implausible value (mmol/L value sent as mg/dL)"
        def implausible = callTool("recordMedicalExam", [
                externalId: "etap2-implausible",
                examTypeCode: "LIPID_PANEL",
                title: "Niewiarygodna wartość",
                date: examDate,
                results: [[markerCode: "CHOL", markerName: "Cholesterol", valueNumeric: 5.2, unit: "mg/dL"]]
        ])

        and: "submitting unknown marker without OTHER_ prefix"
        def badMarker = callTool("recordMedicalExam", [
                externalId: "etap2-bad-marker",
                examTypeCode: "LIPID_PANEL",
                title: "Nieznany marker",
                date: examDate,
                results: [[markerCode: "UNKNOWN_NON_OTHER", markerName: "Test", valueNumeric: 10.0]]
        ])

        then: "all three fail with domain validation errors and nothing is saved"
        badUnit.error != null && badUnit.error.contains("Unsupported unit")
        implausible.error != null && implausible.error.contains("plausibility")
        badMarker.error != null && badMarker.error.contains("OTHER_")
        jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM examinations WHERE device_id = ?", Long, MCP_DEVICE_ID) == 1L
    }

    def "Etap 2: soft duplicate detection warns via possibleDuplicateOf while saving the new exam"() {
        given:
        def examDate = LocalDate.now().minusDays(3).toString()
        def first = callTool("recordMedicalExam", [
                externalId: "etap2-dup-1",
                examTypeCode: "MORPHOLOGY",
                title: "Morfologia 1",
                date: examDate,
                results: [
                        [markerCode: "WBC", markerName: "Leukocyty", valueNumeric: 6.5, unit: "10^3/µL", refRangeLow: 4.0, refRangeHigh: 10.0],
                        [markerCode: "HGB", markerName: "Hemoglobina", valueNumeric: 14.5, unit: "g/dl", refRangeLow: 12.0, refRangeHigh: 18.0]
                ]
        ])

        when: "recording another exam with different externalId but same examTypeCode, date, and marker set"
        def second = callTool("recordMedicalExam", [
                externalId: "etap2-dup-2",
                examTypeCode: "MORPHOLOGY",
                title: "Morfologia 2",
                date: examDate,
                results: [
                        [markerCode: "HGB", markerName: "Hemoglobina", valueNumeric: 14.5, unit: "g/dl", refRangeLow: 12.0, refRangeHigh: 18.0],
                        [markerCode: "WBC", markerName: "Leukocyty", valueNumeric: 6.5, unit: "tys/ul", refRangeLow: 4.0, refRangeHigh: 10.0]
                ]
        ])

        then: "save succeeds and possibleDuplicateOf points to the first exam"
        second.error == null
        second.created == true
        second.id != first.id
        second.possibleDuplicateOf == first.id
    }

    // ==================== ETAP 3: AI CONCLUSIONS REDACTION & RAW HEALTH PILLARS ====================

    def "Etap 3: legacy AI_GENERATED conclusions are redacted in MCP until edited by user, and health pillars return raw facts without scores or AI insights"() {
        given: "an examination with an AI-generated conclusion marked AI_GENERATED in DB"
        def examDate = LocalDate.now().minusDays(2).toString()
        def recorded = callTool("recordMedicalExam", [
                externalId: "etap3-mri-legacy",
                examTypeCode: "OTHER",
                title: "MR jelit",
                date: examDate,
                reportText: "Pogrubienie ściany jelita krętego z cechami stanu zapalnego.",
                results: [
                        [markerCode: "LDL", markerName: "LDL", valueNumeric: 161.0, unit: "mg/dL", refRangeHigh: 130.0]
                ]
        ])
        jdbcTemplate.update(
                "UPDATE examinations SET conclusions = ?, summary = ?, conclusions_source = 'AI_GENERATED' WHERE id = ?::uuid",
                "Błędny wniosek AI: wynik prawidłowy", "Błędne podsumowanie AI", recorded.id)

        when: "reading via getMedicalExamDetail and exportMedicalData"
        def detail = callTool("getMedicalExamDetail", [examId: recorded.id])
        def exported = callTool("exportMedicalData", [:])

        then: "AI-generated conclusions and summary are redacted in MCP"
        detail.conclusions == null
        detail.summary == null
        detail.conclusionsSource == "AI_GENERATED"
        exported.examinations[0].conclusions == null
        exported.examinations[0].summary == null
        exported.examinations[0].conclusionsSource == "AI_GENERATED"

        when: "correcting conclusions via updateMedicalExam"
        def updated = callTool("updateMedicalExam", [
                examId: recorded.id,
                conclusions: "Umiarkowany stan zapalny jelita krętego — zgodnie z opisem radiologicznym"
        ])

        then: "conclusionsSource becomes USER_EDITED and corrected conclusions are returned"
        updated.conclusionsSource == "USER_EDITED"
        updated.conclusions == "Umiarkowany stan zapalny jelita krętego — zgodnie z opisem radiologicznym"

        when: "fetching getHealthPillars and getHealthPillarDetail"
        TestChatModelConfiguration.resetCallCount()
        def pillars = callTool("getHealthPillars", [:])
        def circulatory = callTool("getHealthPillarDetail", [pillarCode: "CIRCULATORY"])

        then: "no 0-100 scores and no AI insights are computed or returned, only raw marker facts"
        pillars.overallAiInsight == null
        pillars.pillars.every { it.score == null && it.aiInsight == null }
        circulatory.score == null
        circulatory.aiInsight == null
        def ldlMarker = circulatory.sections.collectMany { it.markers }.find { it.markerCode == "LDL" }
        ldlMarker != null
        ldlMarker.valueNumeric == 161.0
        ldlMarker.flag == "HIGH"
        ldlMarker.score == null
        TestChatModelConfiguration.getCallCount() == 0
    }

    // ==================== ETAP 4: ANALYTICS READS & PAGINATED EXPORT ====================

    def "Etap 4: getMedicalExams filters by source, getMarkerTrend works without dates, and exportMedicalData paginates completely"() {
        given: "3 examinations on different dates and sources"
        def d1 = LocalDate.now().minusDays(30).toString()
        def d2 = LocalDate.now().minusDays(15).toString()
        def d3 = LocalDate.now().minusDays(1).toString()

        callTool("recordMedicalExam", [
                externalId: "etap4-1", examTypeCode: "LIPID_PANEL", title: "Lipidogram 1", date: d1, source: "MCP_IMPORT",
                results: [[markerCode: "LDL", markerName: "LDL", valueNumeric: 3.5, unit: "mmol/L"]]
        ])
        callTool("recordMedicalExam", [
                externalId: "etap4-2", examTypeCode: "LIPID_PANEL", title: "Lipidogram 2", date: d2, source: "LAB_XML",
                results: [[markerCode: "LDL", markerName: "LDL", valueNumeric: 145.0, unit: "mg/dL"]]
        ])
        callTool("recordMedicalExam", [
                externalId: "etap4-3", examTypeCode: "MORPHOLOGY", title: "Morfologia 3", date: d3, source: "MCP_IMPORT",
                results: [[markerCode: "HGB", markerName: "Hemoglobina", valueNumeric: 15.0, unit: "g/dl"]]
        ])

        when: "filtering getMedicalExams by source=LAB_XML"
        def labXmlExams = callTool("getMedicalExams", [source: "LAB_XML"])

        then:
        labXmlExams.size() == 1
        labXmlExams[0].title == "Lipidogram 2"
        labXmlExams[0].source == "LAB_XML"

        when: "calling getMarkerTrend for LDL without startDate/endDate"
        def trend = callTool("getMarkerTrend", [markerCode: "LDL"])

        then: "returns full canonical series in mg/dL sorted ascending"
        trend.markerCode == "LDL"
        trend.standardUnit == "mg/dL"
        trend.dataPoints.size() == 2
        trend.dataPoints[0].date == d1
        (trend.dataPoints[0].value as BigDecimal) >= 135.0 && (trend.dataPoints[0].value as BigDecimal) <= 136.0
        trend.dataPoints[1].date == d2
        trend.dataPoints[1].value == 145.0

        when: "paginating exportMedicalData with limit=2 and read-only API key"
        def page1 = callTool("exportMedicalData", [limit: 2], TEST_READ_ONLY_API_KEY)
        def page2 = callTool("exportMedicalData", [limit: 2, cursor: page1.nextCursor], TEST_READ_ONLY_API_KEY)

        then: "all 3 examinations with full results are exported across 2 pages without truncation"
        page1.count == 2
        page1.totalMatching == 3
        page1.hasMore == true
        page1.nextCursor != null
        page1.examinations*.title == ["Morfologia 3", "Lipidogram 2"]
        page1.examinations.every { it.results.size() == 1 }

        page2.count == 1
        page2.totalMatching == 3
        page2.hasMore == false
        page2.nextCursor == null
        page2.examinations*.title == ["Lipidogram 1"]
        page2.examinations[0].results.size() == 1
    }
}
