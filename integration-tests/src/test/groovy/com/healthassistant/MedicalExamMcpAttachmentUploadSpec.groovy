package com.healthassistant

import com.github.tomakehurst.wiremock.client.WireMock
import com.healthassistant.medicalexams.api.FileStorageService
import com.healthassistant.medicalexams.api.dto.AttachmentStorageResult
import com.healthassistant.medicalexams.api.dto.SignedUploadUrlResult
import com.healthassistant.medicalexams.api.dto.StoredObjectVerification
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import io.restassured.RestAssured
import io.restassured.response.Response
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import spock.lang.Title

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse
import static com.github.tomakehurst.wiremock.client.WireMock.put
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching

@Title("Feature: MCP Medical Exam Signed URL Attachment Upload & Cleanup")
@Import(FakeGcsStorageConfig)
class MedicalExamMcpAttachmentUploadSpec extends BaseIntegrationSpec {

    private static final String MCP_DEVICE_ID = "test-api-key"

    @Autowired
    InMemoryGcsStorageService fakeGcsStorage

    @Autowired
    org.springframework.context.ApplicationContext applicationContext

    private String sessionId

    def setup() {
        jdbcTemplate.update("DELETE FROM examinations WHERE device_id = ?", MCP_DEVICE_ID)
        fakeGcsStorage.reset()
        sessionId = null
    }

    private Response mcpPost(String token, String session, Object body) {
        def request = RestAssured.given()
                .header("Authorization", "Bearer ${token}")
                .header("Accept", "application/json, text/event-stream")
                .contentType("application/json; charset=UTF-8")
                .body(JsonOutput.toJson(body).getBytes("UTF-8"))
        if (session != null) {
            request.header("Mcp-Session-Id", session)
        }
        return request.post("/mcp").then().extract().response()
    }

    private String openSession(String token) {
        def response = mcpPost(token, null, [jsonrpc: "2.0", id: 0, method: "initialize", params: [
                protocolVersion: "2025-03-26", capabilities: [:], clientInfo: [name: "upload-spec", version: "1"]]])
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

    private def callTool(String name, Map arguments = [:]) {
        sessionId = sessionId ?: openSession(TEST_API_KEY)
        def message = jsonRpc(mcpPost(TEST_API_KEY, sessionId,
                [jsonrpc: "2.0", id: 2, method: "tools/call", params: [name: name, arguments: arguments]]))
        assert message.error == null
        return new JsonSlurper().parseText(message.result.content[0].text as String)
    }

    private static String sha256Hex(byte[] bytes) {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    def "full signed URL upload lifecycle: request -> PUT -> confirm -> visible in detail -> delete cleans GCS"() {
        given: "an examination created via MCP"
        def examDate = LocalDate.now().minusDays(2)
        def recorded = callTool("recordMedicalExam", [
                externalId: "sha256-upload-flow-001",
                examTypeCode: "MORPHOLOGY",
                title: "Morfologia z załącznikiem PDF",
                date: examDate.toString()
        ])
        def examId = recorded.id as String
        byte[] pdfBytes = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF".getBytes(StandardCharsets.UTF_8)
        def pdfHash = sha256Hex(pdfBytes)

        and: "WireMock accepts signed PUT upload"
        wireMockServer.stubFor(put(urlPathMatching("/gcs-upload/.*"))
                .willReturn(aResponse().withStatus(200)))

        when: "requesting a signed upload URL"
        def uploadReq = callTool("requestMedicalExamAttachmentUpload", [
                examId: examId,
                filename: "morfologia_wyniki.pdf",
                contentType: "application/pdf",
                fileSizeBytes: pdfBytes.length,
                sha256: pdfHash
        ])

        then: "PENDING attachment and 15-min signed PUT URL are returned"
        uploadReq.error == null
        uploadReq.alreadyExists == false
        uploadReq.status == "PENDING"
        uploadReq.httpMethod == "PUT"
        uploadReq.contentType == "application/pdf"
        uploadReq.expiresInSeconds == 900
        uploadReq.attachmentId != null
        uploadReq.uploadUrl.startsWith("http://localhost:${wireMockServer.port()}/gcs-upload/")
        uploadReq.objectPath == "medical-exams/MORPHOLOGY/${examDate.year}/${examId}/${uploadReq.attachmentId}_morfologia_wyniki.pdf"

        and: "PENDING attachment is NOT visible in getMedicalExamDetail or getMedicalExams"
        callTool("getMedicalExamDetail", [examId: examId]).attachments == []
        callTool("getMedicalExams", [examType: "MORPHOLOGY"]).find { it.id == examId }.hasPrimaryAttachment == false

        and: "deduplication returns alreadyExists=true without a new uploadUrl"
        def duplicateReq = callTool("requestMedicalExamAttachmentUpload", [
                examId: examId,
                filename: "morfologia_wyniki.pdf",
                contentType: "application/pdf",
                fileSizeBytes: pdfBytes.length,
                sha256: pdfHash
        ])
        duplicateReq.alreadyExists == true
        duplicateReq.uploadUrl == null
        duplicateReq.attachmentId == uploadReq.attachmentId

        and: "confirming BEFORE uploading the object fails with domain error"
        def prematureConfirm = callTool("confirmMedicalExamAttachmentUpload", [attachmentId: uploadReq.attachmentId])
        prematureConfirm.error != null
        prematureConfirm.error.contains("not found in storage")

        when: "client uploads the PDF to the signed URL via HTTP PUT and object lands in GCS"
        def putResponse = RestAssured.given()
                .header("Content-Type", "application/pdf")
                .body(pdfBytes)
                .put(uploadReq.uploadUrl as String)
                .then().extract()
        assert putResponse.statusCode() == 200
        fakeGcsStorage.putObject(uploadReq.objectPath as String, pdfBytes, "application/pdf")

        and: "client confirms the upload"
        def confirmed = callTool("confirmMedicalExamAttachmentUpload", [attachmentId: uploadReq.attachmentId])

        then: "attachment transitions to READY with signed download URL"
        confirmed.error == null
        confirmed.confirmed == true
        confirmed.status == "READY"
        confirmed.isPrimary == true
        confirmed.attachmentId == uploadReq.attachmentId
        confirmed.publicUrl.startsWith("https://storage.googleapis.com/health-assistant-medical-exams/")

        and: "getMedicalExamDetail and getMedicalExams now expose the attachment with signed URL"
        def detail = callTool("getMedicalExamDetail", [examId: examId])
        detail.attachments.size() == 1
        detail.attachments[0].id == uploadReq.attachmentId
        detail.attachments[0].filename == "morfologia_wyniki.pdf"
        detail.attachments[0].isPrimary == true
        detail.attachments[0].publicUrl.startsWith("https://storage.googleapis.com/health-assistant-medical-exams/")

        def summary = callTool("getMedicalExams", [examType: "MORPHOLOGY"]).find { it.id == examId }
        summary.hasPrimaryAttachment == true
        summary.primaryAttachmentUrl.startsWith("https://storage.googleapis.com/health-assistant-medical-exams/")

        when: "deleting the examination via deleteMedicalExam"
        def deleted = callTool("deleteMedicalExam", [examId: examId])

        then: "exam, attachment DB row, and GCS object are all deleted"
        deleted.deleted == true
        jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM examination_attachments WHERE examination_id = ?::uuid",
                Long, examId) == 0L
        fakeGcsStorage.deletedKeys.contains(uploadReq.objectPath as String)
        !fakeGcsStorage.hasObject(uploadReq.objectPath as String)
    }

    def "confirmMedicalExamAttachmentUpload rejects object when SHA-256 hash does not match"() {
        given:
        def recorded = callTool("recordMedicalExam", [
                externalId: "sha256-mismatch-test",
                examTypeCode: "MORPHOLOGY",
                title: "Morfologia zły hash",
                date: LocalDate.now().minusDays(1).toString()
        ])
        byte[] expectedBytes = "expected-file-content-123".getBytes(StandardCharsets.UTF_8)
        byte[] tamperedBytes = "tampered-file-content-999".getBytes(StandardCharsets.UTF_8)
        assert expectedBytes.length == tamperedBytes.length

        def uploadReq = callTool("requestMedicalExamAttachmentUpload", [
                examId: recorded.id,
                filename: "report.pdf",
                contentType: "application/pdf",
                fileSizeBytes: expectedBytes.length,
                sha256: sha256Hex(expectedBytes)
        ])
        fakeGcsStorage.putObject(uploadReq.objectPath as String, tamperedBytes, "application/pdf")

        when:
        def confirmed = callTool("confirmMedicalExamAttachmentUpload", [attachmentId: uploadReq.attachmentId])

        then:
        confirmed.error != null
        confirmed.error.contains("SHA-256")
        callTool("getMedicalExamDetail", [examId: recorded.id]).attachments == []
    }

    def "expired PENDING attachments older than 24 hours are cleaned up by scheduler"() {
        given:
        def recorded = callTool("recordMedicalExam", [
                externalId: "sha256-stale-pending",
                examTypeCode: "MORPHOLOGY",
                title: "Morfologia przeterminowany pending",
                date: LocalDate.now().minusDays(1).toString()
        ])
        byte[] bytes = "abandoned upload".getBytes(StandardCharsets.UTF_8)
        def uploadReq = callTool("requestMedicalExamAttachmentUpload", [
                examId: recorded.id,
                filename: "abandoned.pdf",
                contentType: "application/pdf",
                fileSizeBytes: bytes.length,
                sha256: sha256Hex(bytes)
        ])
        fakeGcsStorage.putObject(uploadReq.objectPath as String, bytes, "application/pdf")

        and: "attachment created_at is backdated by 25 hours"
        jdbcTemplate.update(
                "UPDATE examination_attachments SET created_at = NOW() - INTERVAL '25 hours' WHERE id = ?::uuid",
                uploadReq.attachmentId)

        when: "running the cleanup scheduler"
        def scheduler = applicationContext.getBean("pendingAttachmentCleanupScheduler")
        int cleaned = scheduler.cleanupExpiredPendingAttachments()

        then:
        cleaned >= 1
        jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM examination_attachments WHERE id = ?::uuid",
                Long, uploadReq.attachmentId) == 0L
        fakeGcsStorage.deletedKeys.contains(uploadReq.objectPath as String)
    }

    @TestConfiguration
    static class FakeGcsStorageConfig {

        @Bean
        @Primary
        InMemoryGcsStorageService fakeGcsStorage() {
            return new InMemoryGcsStorageService()
        }
    }

    static class InMemoryGcsStorageService implements FileStorageService {

        private final Map<String, StoredBlob> objects = new ConcurrentHashMap<>()
        final List<String> deletedKeys = Collections.synchronizedList(new ArrayList<>())

        void reset() {
            objects.clear()
            deletedKeys.clear()
        }

        void putObject(String key, byte[] bytes, String contentType) {
            objects.put(key, new StoredBlob(bytes, contentType))
        }

        boolean hasObject(String key) {
            return objects.containsKey(key)
        }

        @Override
        AttachmentStorageResult store(UUID examId, String examTypeCode, String filename, String contentType, byte[] data) {
            def key = "medical-exams/${examTypeCode}/${LocalDate.now().year}/${examId}/${UUID.randomUUID()}_${filename}"
            objects.put(key, new StoredBlob(data, contentType))
            return new AttachmentStorageResult(key, generateDownloadUrl(key), null, "GCS")
        }

        @Override
        void delete(String storageKey) {
            deletedKeys.add(storageKey)
            objects.remove(storageKey)
        }

        @Override
        String generateDownloadUrl(String storageKey) {
            return "https://storage.googleapis.com/health-assistant-medical-exams/${storageKey}?X-Goog-Signature=signed"
        }

        @Override
        SignedUploadUrlResult generateUploadUrl(UUID examId, String examTypeCode, int year,
                                                UUID attachmentId, String filename, String contentType, Duration ttl) {
            def safe = filename.replaceAll("[^a-zA-Z0-9._-]", "_")
            def key = "medical-exams/${examTypeCode}/${year}/${examId}/${attachmentId}_${safe}"
            def url = "http://localhost:${BaseIntegrationSpec.wireMockServer.port()}/gcs-upload/${key}"
            return new SignedUploadUrlResult(url, key, "GCS", Instant.now().plus(ttl))
        }

        @Override
        Optional<StoredObjectVerification> verifyUploadedObject(String storageKey, long expectedSizeBytes) {
            def blob = objects.get(storageKey)
            if (blob == null) {
                return Optional.empty()
            }
            if (blob.bytes.length != expectedSizeBytes) {
                return Optional.of(new StoredObjectVerification(blob.bytes.length, null, blob.contentType))
            }
            def hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(blob.bytes))
            return Optional.of(new StoredObjectVerification(blob.bytes.length, hash, blob.contentType))
        }

        private record StoredBlob(byte[] bytes, String contentType) {}
    }
}
