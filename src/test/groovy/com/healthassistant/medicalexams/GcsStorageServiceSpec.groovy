package com.healthassistant.medicalexams

import com.google.cloud.ReadChannel
import com.google.cloud.storage.Blob
import com.google.cloud.storage.BlobId
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import spock.lang.Specification
import spock.lang.Title

import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.TimeUnit

@Title("GcsStorageService - V4 signed PUT upload URLs and streamed SHA-256 verification")
class GcsStorageServiceSpec extends Specification {

    Storage storage = Mock()
    GcsStorageService service = new GcsStorageService(storage, "health-assistant-medical-exams", 168)

    def "generateUploadUrl builds expected GCS path and requests V4 PUT signed URL"() {
        given:
        def examId = UUID.randomUUID()
        def attachmentId = UUID.randomUUID()
        def expectedUrl = URI.create("https://storage.googleapis.com/health-assistant-medical-exams/signed-put").toURL()
        BlobInfo capturedBlobInfo = null

        when:
        def result = service.generateUploadUrl(
                examId, "MORPHOLOGY", 2026, attachmentId, "wyniki krwi (1).pdf",
                "application/pdf", Duration.ofMinutes(15))

        then:
        1 * storage.signUrl(_ as BlobInfo, 900L, TimeUnit.SECONDS, _ as Storage.SignUrlOption[]) >> { BlobInfo bi, long d, TimeUnit u, Storage.SignUrlOption[] opts ->
            capturedBlobInfo = bi
            return expectedUrl
        }
        capturedBlobInfo.bucket == "health-assistant-medical-exams"
        capturedBlobInfo.contentType == "application/pdf"
        capturedBlobInfo.name == "medical-exams/MORPHOLOGY/2026/${examId}/${attachmentId}_wyniki_krwi__1_.pdf"
        result.uploadUrl() == expectedUrl.toString()
        result.storageKey() == capturedBlobInfo.name
        result.storageProvider() == "GCS"
    }

    def "verifyUploadedObject returns empty when blob does not exist"() {
        given:
        def key = "medical-exams/MORPHOLOGY/2026/id/file.pdf"
        storage.get(BlobId.of("health-assistant-medical-exams", key)) >> null

        expect:
        service.verifyUploadedObject(key, 100L).isEmpty()
    }

    def "verifyUploadedObject skips reading bytes when actual size does not match expected size"() {
        given:
        def key = "medical-exams/MORPHOLOGY/2026/id/file.pdf"
        Blob blob = Mock()
        storage.get(BlobId.of("health-assistant-medical-exams", key)) >> blob
        blob.exists() >> true
        blob.getSize() >> 999L
        blob.getContentType() >> "application/pdf"

        when:
        def result = service.verifyUploadedObject(key, 100L)

        then:
        result.isPresent()
        result.get().sizeBytes() == 999L
        result.get().sha256Hex() == null
        0 * blob.reader()
    }

    def "verifyUploadedObject streams blob and computes exact lowercase hex SHA-256"() {
        given:
        def key = "medical-exams/MORPHOLOGY/2026/id/file.pdf"
        byte[] content = "%PDF-1.4 sample lab report bytes".getBytes(StandardCharsets.UTF_8)
        def expectedHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))
        Blob blob = Mock()
        ReadChannel channel = Mock()
        int offset = 0

        storage.get(BlobId.of("health-assistant-medical-exams", key)) >> blob
        blob.exists() >> true
        blob.getSize() >> content.length
        blob.getContentType() >> "application/pdf"
        blob.reader() >> channel
        channel.read(_ as ByteBuffer) >> { ByteBuffer buf ->
            if (offset >= content.length) {
                return -1
            }
            int len = Math.min(buf.remaining(), content.length - offset)
            buf.put(content, offset, len)
            offset += len
            return len
        }

        when:
        def result = service.verifyUploadedObject(key, content.length)

        then:
        result.isPresent()
        result.get().sizeBytes() == content.length
        result.get().sha256Hex() == expectedHash
        1 * channel.close()
    }
}
