-- V4 tasks predate worker leases. Backfill the immutable uploader within Flyway's
-- transaction. The two migration policies never become visible to other sessions.
ALTER TABLE document_ingest ADD COLUMN uploaded_by uuid;
CREATE POLICY ingest_migrate ON document_ingest FOR ALL USING (true);
CREATE POLICY version_migrate ON document_version FOR SELECT USING (true);
UPDATE document_ingest i SET uploaded_by = v.uploaded_by FROM document_version v
WHERE (i.tenant_id, i.document_id, i.version_no) = (v.tenant_id, v.document_id, v.version_no);
DROP POLICY version_migrate ON document_version;
DROP POLICY ingest_migrate ON document_ingest;

ALTER TABLE document_version ADD UNIQUE (tenant_id, document_id, version_no, uploaded_by);
ALTER TABLE document_ingest
    ALTER COLUMN uploaded_by SET NOT NULL,
    ADD FOREIGN KEY (tenant_id, document_id, version_no, uploaded_by)
        REFERENCES document_version (tenant_id, document_id, version_no, uploaded_by),
    DROP CONSTRAINT document_ingest_state_check,
    ADD COLUMN lease_id uuid UNIQUE,
    ADD COLUMN lease_until timestamptz,
    ADD COLUMN attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    ADD COLUMN available_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN scanned_at timestamptz,
    ADD COLUMN parsed_at timestamptz,
    ADD COLUMN parts jsonb,
    ADD CONSTRAINT ingest_state CHECK (state IN ('PENDING_SCAN', 'SCANNING', 'PARSING', 'PARSED',
        'NEEDS_REVIEW', 'PARSE_FAILED', 'REJECTED', 'SUPERSEDED', 'ACCESS_REVOKED', 'FAILED')),
    ADD CHECK ((lease_id IS NULL) = (lease_until IS NULL)),
    ADD CHECK ((state IN ('SCANNING', 'PARSING')) = (lease_id IS NOT NULL)),
    ADD CHECK (state NOT IN ('PARSING', 'PARSED', 'NEEDS_REVIEW', 'PARSE_FAILED') OR scanned_at IS NOT NULL),
    ADD CHECK ((state = 'PARSED') = (parts IS NOT NULL)),
    ADD CHECK ((state = 'PARSED') = (parsed_at IS NOT NULL)),
    ADD CHECK (parts IS NULL OR (jsonb_typeof(parts) = 'array' AND jsonb_array_length(parts) BETWEEN 1 AND 4000));

CREATE INDEX ingest_ready ON document_ingest (available_at, created_at)
    WHERE state IN ('PENDING_SCAN', 'SCANNING', 'PARSING');

-- Dispatch is transaction-local. It grants queue access only. Reading an object
-- still requires binding the uploader and passing the normal document RLS.
CREATE POLICY ingest_dispatch_read ON document_ingest FOR SELECT USING (
    current_setting('insurepulse.dispatch', true) = 'on'
);
CREATE POLICY ingest_dispatch_write ON document_ingest FOR UPDATE USING (
    current_setting('insurepulse.dispatch', true) = 'on'
) WITH CHECK (current_setting('insurepulse.dispatch', true) = 'on');
