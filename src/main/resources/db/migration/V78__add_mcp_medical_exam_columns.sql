ALTER TABLE examinations
    ADD COLUMN external_id VARCHAR(255);

CREATE UNIQUE INDEX uq_examinations_device_external_id
    ON examinations(device_id, external_id)
    WHERE external_id IS NOT NULL;

ALTER TABLE examination_attachments
    ADD COLUMN upload_status VARCHAR(20) NOT NULL DEFAULT 'READY',
    ADD COLUMN sha256 VARCHAR(64);

CREATE INDEX idx_examination_attachments_exam_sha256
    ON examination_attachments(examination_id, sha256)
    WHERE sha256 IS NOT NULL;

CREATE INDEX idx_examination_attachments_pending_created
    ON examination_attachments(upload_status, created_at)
    WHERE upload_status = 'PENDING';
