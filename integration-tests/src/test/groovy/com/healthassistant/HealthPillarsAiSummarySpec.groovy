package com.healthassistant

import spock.lang.Title

import java.time.LocalDate

@Title("Feature: Health Pillars Raw Facts (No AI Insights or Scores)")
class HealthPillarsAiSummarySpec extends BaseIntegrationSpec {

    private static final String DEVICE_ID = "test-hp-ai"
    private static final String SECRET = "dGVzdC1zZWNyZXQtMTIz"
    private static final String DIFF_DEVICE_ID = "test-hp-ai-d2"
    private static final String BASE_PATH = "/v1/medical-exams"
    private static final String PILLARS_PATH = "/v1/medical-exams/health-pillars"

    def setup() {
        jdbcTemplate.update("DELETE FROM examinations WHERE device_id = ?", DEVICE_ID)
        jdbcTemplate.update("DELETE FROM examinations WHERE device_id = ?", DIFF_DEVICE_ID)
        jdbcTemplate.update("DELETE FROM health_pillar_ai_summaries WHERE device_id = ?", DEVICE_ID)
        jdbcTemplate.update("DELETE FROM health_pillar_ai_summaries WHERE device_id = ?", DIFF_DEVICE_ID)
        TestChatModelConfiguration.resetResponse()
        TestChatModelConfiguration.resetCallCount()
    }

    def cleanup() {
        TestChatModelConfiguration.resetResponse()
    }

    def "should not invoke AI and return null overallAiInsight and null scores when no lab data exists"() {
        when: "I fetch health pillars with no lab data"
        def response = authenticatedGetRequest(DEVICE_ID, SECRET, PILLARS_PATH)
                .get(PILLARS_PATH)
                .then()
                .extract()

        then: "response status is 200"
        response.statusCode() == 200

        and: "overallAiInsight and per-pillar insights and scores are null"
        def body = response.body().jsonPath()
        body.get("overallAiInsight") == null
        def pillars = body.getList("pillars")
        pillars.size() == 5
        pillars.every { it.score == null && it.aiInsight == null }

        and: "AI model was never called"
        TestChatModelConfiguration.getCallCount() == 0
    }

    def "should not invoke AI when lab data exists in summary endpoint"() {
        given: "lab data exists for the device"
        createExamWithResult(DEVICE_ID, SECRET, LocalDate.now(), "HGB", "Hemoglobina", 14.0, 12.0, 16.0)
        TestChatModelConfiguration.setResponse("Should never be returned")
        TestChatModelConfiguration.resetCallCount()

        when: "I fetch health pillars"
        def response = authenticatedGetRequest(DEVICE_ID, SECRET, PILLARS_PATH)
                .get(PILLARS_PATH)
                .then()
                .extract()

        then: "response status is 200 with raw facts and no AI text or scores"
        response.statusCode() == 200
        def body = response.body().jsonPath()
        body.get("overallAiInsight") == null
        def pillars = body.getList("pillars")
        pillars.every { it.score == null && it.aiInsight == null }
        pillars.find { it.pillarCode == "BLOOD_IMMUNITY" }.latestDataDate != null

        and: "AI model was never called"
        TestChatModelConfiguration.getCallCount() == 0
    }

    def "should return raw marker facts without AI insight or score in detail endpoint"() {
        given: "lab data exists for CIRCULATORY"
        createExamWithResult(DEVICE_ID, SECRET, LocalDate.now(), "LDL", "LDL", 161.0, 0.0, 130.0)
        TestChatModelConfiguration.setResponse("Should never be returned")
        TestChatModelConfiguration.resetCallCount()

        when: "I fetch CIRCULATORY detail"
        def path = "${PILLARS_PATH}/CIRCULATORY"
        def response = authenticatedGetRequest(DEVICE_ID, SECRET, path)
                .get(path)
                .then()
                .extract()

        then: "response status is 200 with null score, null aiInsight, and raw LDL HIGH flag"
        response.statusCode() == 200
        def body = response.body().jsonPath()
        body.get("score") == null
        body.get("aiInsight") == null
        def lipidSection = body.getList("sections").find { it.sectionCode == "LIPID_PROFILE" }
        lipidSection.score == null
        def ldl = lipidSection.markers.find { it.markerCode == "LDL" }
        ldl.flag == "HIGH"
        ldl.score == null
        (ldl.valueNumeric as BigDecimal) == 161.0

        and: "AI model was never called"
        TestChatModelConfiguration.getCallCount() == 0
    }

    def "should continue returning 200 raw facts even if AI model throws"() {
        given: "lab data exists and AI is configured to throw"
        createExamWithResult(DEVICE_ID, SECRET, LocalDate.now(), "HGB", "Hemoglobina", 14.0, 12.0, 16.0)
        TestChatModelConfiguration.setThrowOnAllCalls()
        TestChatModelConfiguration.resetCallCount()

        when: "I fetch health pillars summary and detail"
        def summaryResponse = authenticatedGetRequest(DEVICE_ID, SECRET, PILLARS_PATH)
                .get(PILLARS_PATH)
                .then()
                .extract()
        def detailPath = "${PILLARS_PATH}/BLOOD_IMMUNITY"
        def detailResponse = authenticatedGetRequest(DEVICE_ID, SECRET, detailPath)
                .get(detailPath)
                .then()
                .extract()

        then: "both succeed with 200 and zero AI calls"
        summaryResponse.statusCode() == 200
        summaryResponse.body().jsonPath().get("overallAiInsight") == null
        detailResponse.statusCode() == 200
        detailResponse.body().jsonPath().get("aiInsight") == null
        TestChatModelConfiguration.getCallCount() == 0
    }

    // ===================== Helper methods =====================

    private String createExamWithResult(String deviceId, String secret, LocalDate date,
                                         String markerCode, String markerName,
                                         double value, Double refLow, Double refHigh) {
        def examId = createExaminationOnDate(deviceId, secret, date)
        addSingleResult(deviceId, secret, examId, markerCode, markerName, value, refLow, refHigh)
        return examId
    }

    private String createExaminationOnDate(String deviceId, String secret, LocalDate date) {
        def request = """
        {
            "examTypeCode": "MORPHOLOGY",
            "title": "Health pillar AI test exam",
            "date": "${date}"
        }
        """
        def response = authenticatedPostRequestWithBody(deviceId, secret, BASE_PATH, request)
                .post(BASE_PATH)
                .then()
                .statusCode(201)
                .extract()
        return response.body().jsonPath().getString("id")
    }

    private void addSingleResult(String deviceId, String secret, String examId,
                                  String markerCode, String markerName,
                                  double value, Double refLow, Double refHigh) {
        def refLowJson = refLow != null ? refLow.toString() : "null"
        def refHighJson = refHigh != null ? refHigh.toString() : "null"
        def request = """
        {
            "results": [
                {
                    "markerCode": "${markerCode}",
                    "markerName": "${markerName}",
                    "category": "LAB",
                    "valueNumeric": ${value},
                    "refRangeLow": ${refLowJson},
                    "refRangeHigh": ${refHighJson},
                    "sortOrder": 1
                }
            ]
        }
        """
        authenticatedPostRequestWithBody(deviceId, secret, "${BASE_PATH}/${examId}/results", request)
                .post("${BASE_PATH}/${examId}/results")
                .then()
                .statusCode(201)
    }
}
