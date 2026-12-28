package com.healthassistant

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import io.restassured.RestAssured
import io.restassured.response.Response
import spock.lang.Title

import java.time.LocalDate

@Title("Feature: MCP Medical Exam Write, Update, and Delete Tools")
class MedicalExamMcpSpec extends BaseIntegrationSpec {

    private static final String MCP_DEVICE_ID = "test-api-key"

    private String sessionId

    def setup() {
        jdbcTemplate.update("DELETE FROM examinations WHERE device_id = ?", MCP_DEVICE_ID)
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
                protocolVersion: "2025-03-26", capabilities: [:], clientInfo: [name: "medical-exam-mcp-spec", version: "1"]]])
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

    private List<Map> listTools() {
        sessionId = sessionId ?: openSession(TEST_API_KEY)
        return jsonRpc(mcpPost(TEST_API_KEY, sessionId, [jsonrpc: "2.0", id: 1, method: "tools/list"])).result.tools
    }

    private def callTool(String name, Map arguments = [:]) {
        sessionId = sessionId ?: openSession(TEST_API_KEY)
        def message = jsonRpc(mcpPost(TEST_API_KEY, sessionId,
                [jsonrpc: "2.0", id: 2, method: "tools/call", params: [name: name, arguments: arguments]]))
        assert message.error == null
        return new JsonSlurper().parseText(message.result.content[0].text as String)
    }

    // ==================== TOOL REGISTRATION & SECURITY ====================

    def "MCP tools/list includes all new medical exam write tools and preserves all 19 finance tools"() {
        when:
        def tools = listTools()
        def names = tools.collect { it.name as String }

        then: "all 6 new medical exam tools are registered"
        names.containsAll([
                "recordMedicalExam",
                "requestMedicalExamAttachmentUpload",
                "confirmMedicalExamAttachmentUpload",
                "deleteMedicalExam",
                "updateMedicalExam",
                "exportMedicalData"
        ])

        and: "total tool count is 57 original + 6 medical exam MCP tools = 63, with 19 finance tools unchanged"
        names.size() == 63
        names.count { it.startsWith("finance") } == 19
    }

    def "read-only API key cannot call new medical exam write tool: #toolName"() {
        given:
        def roSession = openSession(TEST_READ_ONLY_API_KEY)

        when:
        def response = mcpPost(TEST_READ_ONLY_API_KEY, roSession, [
                jsonrpc: "2.0", id: 5, method: "tools/call",
                params: [name: toolName, arguments: [:]]
        ])

        then:
        response.statusCode() == 403
        response.jsonPath().getString("code") == "API_KEY_READ_ONLY"

        where:
        toolName << [
                "recordMedicalExam",
                "requestMedicalExamAttachmentUpload",
                "confirmMedicalExamAttachmentUpload",
                "deleteMedicalExam",
                "updateMedicalExam"
        ]
    }

    // ==================== recordMedicalExam + READ TOOLS PARITY ====================

    def "recordMedicalExam creates examination with results and getMedicalExamDetail returns matching shape"() {
        given:
        def examDate = LocalDate.now().minusDays(3).toString()

        when: "recording a lab exam via MCP"
        def recorded = callTool("recordMedicalExam", [
                externalId: "sha256-morphology-001",
                examTypeCode: "MORPHOLOGY",
                title: "Morfologia krwi (pełna)",
                date: examDate,
                laboratory: "Diagnostyka",
                orderingDoctor: "dr Jan Kowalski",
                conclusions: "Podwyższone leukocyty",
                notes: "Na czczo",
                results: [
                        [
                                markerCode: "WBC",
                                markerName: "Leukocyty",
                                valueNumeric: 12.4,
                                unit: "tys/ul",
                                refRangeLow: 4.0,
                                refRangeHigh: 10.0
                        ],
                        [
                                markerCode: "HGB",
                                markerName: "Hemoglobina",
                                valueNumeric: 15.2,
                                unit: "g/dl",
                                refRangeLow: 12.0,
                                refRangeHigh: 18.0
                        ],
                        [
                                markerCode: "OTHER_CALPROTECTIN",
                                markerName: "Kalprotektyna w kale",
                                valueText: "Obecny stan zapalny",
                                flag: "ABNORMAL"
                        ]
                ]
        ])

        then: "recordMedicalExam returns created=true with full detail and counts"
        recorded.error == null
        recorded.created == true
        recorded.id != null
        recorded.examTypeCode == "MORPHOLOGY"
        recorded.title == "Morfologia krwi (pełna)"
        recorded.date == examDate
        recorded.status == "ABNORMAL"
        recorded.displayType == "LAB_RESULTS_TABLE"
        recorded.specialties.contains("HEMATOLOGY")
        recorded.laboratory == "Diagnostyka"
        recorded.orderingDoctor == "dr Jan Kowalski"
        recorded.conclusions == "Podwyższone leukocyty"
        recorded.notes == "Na czczo"
        recorded.source == "MCP_IMPORT"
        recorded.resultCount == 3
        recorded.abnormalCount == 2
        recorded.results.size() == 3

        and: "flags are calculated from reference ranges or preserved when explicit"
        recorded.results.find { it.markerCode == "WBC" }.flag == "HIGH"
        recorded.results.find { it.markerCode == "HGB" }.flag == "NORMAL"
        recorded.results.find { it.markerCode == "OTHER_CALPROTECTIN" }.flag == "ABNORMAL"

        when: "reading back via getMedicalExamDetail, getMedicalExams, getMarkerTrend, and getHealthPillars"
        def detail = callTool("getMedicalExamDetail", [examId: recorded.id])
        def examsList = callTool("getMedicalExams", [examType: "MORPHOLOGY"])
        def trend = callTool("getMarkerTrend", [
                markerCode: "WBC",
                startDate: LocalDate.now().minusDays(30).toString(),
                endDate: LocalDate.now().toString()
        ])
        def pillars = callTool("getHealthPillars", [:])

        then: "getMedicalExamDetail matches recordMedicalExam fields"
        detail.id == recorded.id
        detail.examTypeCode == recorded.examTypeCode
        detail.title == recorded.title
        detail.date == recorded.date
        detail.status == recorded.status
        detail.displayType == recorded.displayType
        detail.specialties == recorded.specialties
        detail.laboratory == recorded.laboratory
        detail.orderingDoctor == recorded.orderingDoctor
        detail.conclusions == recorded.conclusions
        detail.notes == recorded.notes
        detail.source == recorded.source
        detail.results.size() == 3
        detail.attachments == []
        detail.linkedExaminations == []

        and: "exam appears in getMedicalExams summary with resultCount and abnormalCount"
        def summary = examsList.find { it.id == recorded.id }
        summary != null
        summary.resultCount == 3
        summary.abnormalCount == 2
        summary.hasPrimaryAttachment == false

        and: "WBC result appears in getMarkerTrend"
        trend.markerCode == "WBC"
        trend.dataPoints.any { it.examId == recorded.id }

        and: "health pillars endpoint returns valid dashboard"
        pillars.pillars.size() > 0
    }

    def "recordMedicalExam is idempotent by externalId and never duplicates"() {
        given:
        def payload = [
                externalId: "sha256-idempotent-exam",
                examTypeCode: "MORPHOLOGY",
                title: "Morfologia idempotentna",
                date: LocalDate.now().minusDays(2).toString(),
                results: [
                        [markerCode: "HGB", markerName: "Hemoglobina", valueNumeric: 14.5, unit: "g/dl", refRangeLow: 12.0, refRangeHigh: 18.0]
                ]
        ]

        when: "calling recordMedicalExam twice with the same externalId"
        def first = callTool("recordMedicalExam", payload)
        def second = callTool("recordMedicalExam", payload)

        then: "first creates, second returns existing with created=false"
        first.created == true
        second.created == false
        second.id == first.id
        second.resultCount == 1
        second.abnormalCount == 0
        second.status == "COMPLETED"

        and: "only one row exists in database"
        jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM examinations WHERE device_id = ? AND external_id = ?",
                Long, MCP_DEVICE_ID, "sha256-idempotent-exam") == 1L
    }

    def "recordMedicalExam sets DESCRIPTIVE_WITH_IMAGES when reportText is provided without numeric results"() {
        when:
        def recorded = callTool("recordMedicalExam", [
                externalId: "sha256-colonoscopy-001",
                examTypeCode: "COLONOSCOPY",
                title: "Kolonoskopia diagnostyczna",
                date: LocalDate.now().minusDays(5).toString(),
                reportText: "Jelito grube obejrzane do kątnicy. Błona śluzowa bez zmian zapalnych.",
                conclusions: "Obraz prawidłowy"
        ])

        then:
        recorded.created == true
        recorded.status == "COMPLETED"
        recorded.displayType == "DESCRIPTIVE_WITH_IMAGES"
        recorded.resultCount == 0
        recorded.abnormalCount == 0
    }

    def "recordMedicalExam returns structured domain validation errors via MCP"() {
        when: "passing unknown examTypeCode"
        def unknownType = callTool("recordMedicalExam", [
                externalId: "ext-bad-type",
                examTypeCode: "NO_SUCH_TYPE",
                title: "Test",
                date: LocalDate.now().toString()
        ])

        and: "passing future date"
        def futureDate = callTool("recordMedicalExam", [
                externalId: "ext-future-date",
                examTypeCode: "MORPHOLOGY",
                title: "Test",
                date: LocalDate.now().plusDays(1).toString()
        ])

        and: "passing result without valueNumeric or valueText"
        def emptyResult = callTool("recordMedicalExam", [
                externalId: "ext-empty-result",
                examTypeCode: "MORPHOLOGY",
                title: "Test",
                date: LocalDate.now().toString(),
                results: [[markerCode: "WBC", markerName: "Leukocyty"]]
        ])

        then: "all return domain ToolError JSON"
        unknownType.error != null
        unknownType.error.contains("MORPHOLOGY")
        futureDate.error != null
        futureDate.error.contains("future")
        emptyResult.error != null
        emptyResult.error.contains("valueNumeric")
    }

    // ==================== updateMedicalExam ====================

    def "updateMedicalExam updates descriptive fields like conclusions without clearing other fields"() {
        given:
        def recorded = callTool("recordMedicalExam", [
                externalId: "sha256-mri-update",
                examTypeCode: "OTHER",
                title: "MR jelit",
                date: "2026-07-28",
                reportText: "Pogrubienie ściany jelita krętego z cechami stanu zapalnego.",
                conclusions: "Błędne podsumowanie AI: wynik prawidłowy"
        ])

        when:
        def updated = callTool("updateMedicalExam", [
                examId: recorded.id,
                conclusions: "Cechy stanu zapalnego jelita krętego — wymaga konsultacji gastroenterologicznej"
        ])

        then:
        updated.error == null
        updated.id == recorded.id
        updated.title == "MR jelit"
        updated.reportText == "Pogrubienie ściany jelita krętego z cechami stanu zapalnego."
        updated.conclusions == "Cechy stanu zapalnego jelita krętego — wymaga konsultacji gastroenterologicznej"
    }

    // ==================== deleteMedicalExam ====================

    def "deleteMedicalExam deletes examination and its results, and errors for non-existent examId"() {
        given:
        def recorded = callTool("recordMedicalExam", [
                externalId: "sha256-to-delete",
                examTypeCode: "MORPHOLOGY",
                title: "Do usunięcia",
                date: LocalDate.now().minusDays(1).toString(),
                results: [
                        [markerCode: "WBC", markerName: "Leukocyty", valueNumeric: 6.5, unit: "tys/ul"]
                ]
        ])

        when: "deleting the examination"
        def deleted = callTool("deleteMedicalExam", [examId: recorded.id])

        then:
        deleted.deleted == true
        deleted.examId == recorded.id

        and: "exam and lab results are gone from DB"
        jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM examinations WHERE id = ?::uuid", Long, recorded.id) == 0L
        jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM lab_results WHERE examination_id = ?::uuid", Long, recorded.id) == 0L

        when: "deleting again (non-existent examId)"
        def secondDelete = callTool("deleteMedicalExam", [examId: recorded.id])

        then: "returns error, not silent success"
        secondDelete.error != null
        secondDelete.error.contains("not found")
    }
}
