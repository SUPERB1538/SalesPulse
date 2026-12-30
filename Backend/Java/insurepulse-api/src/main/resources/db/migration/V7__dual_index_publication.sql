-- Search progress is independent of parsing and vector construction.
ALTER TABLE document_ingest
    ADD COLUMN search_state text NOT NULL DEFAULT 'PENDING'
        CHECK (search_state IN ('PENDING', 'INDEXING', 'READY', 'FAILED', 'PURGING', 'PURGED')),
    ADD COLUMN search_lease uuid UNIQUE,
    ADD COLUMN search_until timestamptz,
    ADD COLUMN search_after timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN search_attempts integer NOT NULL DEFAULT 0 CHECK (search_attempts >= 0),
    ADD COLUMN indexed_at timestamptz,
    ADD CHECK ((search_state IN ('INDEXING', 'PURGING')) = (search_lease IS NOT NULL)),
    ADD CHECK ((search_lease IS NULL) = (search_until IS NULL)),
    ADD CHECK (search_state NOT IN ('INDEXING', 'READY') OR vector_state = 'VECTORIZED'),
    ADD CHECK (search_state <> 'READY' OR indexed_at IS NOT NULL);
CREATE INDEX document_search_pending ON document_ingest (search_after, vectorized_at)
    WHERE search_state <> 'PURGED' AND vector_state IN ('VECTORIZED','FAILED','SKIPPED');

-- A reviewer needs both an explicit assignment and live document access.
CREATE TABLE document_reviewer (
    tenant_id uuid NOT NULL,
    document_id uuid NOT NULL,
    account_id uuid NOT NULL,
    PRIMARY KEY (tenant_id, document_id, account_id),
    FOREIGN KEY (tenant_id, document_id) REFERENCES document,
    FOREIGN KEY (tenant_id, account_id) REFERENCES account
);

CREATE TABLE document_release (
    tenant_id uuid NOT NULL,
    document_id uuid NOT NULL,
    version_no integer NOT NULL,
    status text NOT NULL CHECK (status IN ('SUBMITTED','APPROVED','REJECTED','PUBLISHED','REPLACED','WITHDRAWN')),
    reviewed_by uuid,
    published_by uuid,
    valid_from timestamptz,
    valid_until timestamptz,
    replaces integer,
    PRIMARY KEY (tenant_id, document_id, version_no),
    FOREIGN KEY (tenant_id, document_id, version_no) REFERENCES document_ingest,
    FOREIGN KEY (tenant_id, document_id, replaces) REFERENCES document_release,
    FOREIGN KEY (tenant_id, reviewed_by) REFERENCES account,
    FOREIGN KEY (tenant_id, published_by) REFERENCES account,
    CHECK (replaces < version_no),
    CHECK ((status = 'SUBMITTED') = (reviewed_by IS NULL)),
    CHECK ((status IN ('PUBLISHED','REPLACED','WITHDRAWN')) = (published_by IS NOT NULL)),
    CHECK ((published_by IS NULL) = (valid_from IS NULL)),
    CHECK (published_by <> reviewed_by),
    CHECK (valid_until IS NULL OR valid_until > valid_from)
);
CREATE UNIQUE INDEX one_publication ON document_release (tenant_id, document_id) WHERE status = 'PUBLISHED';

CREATE TABLE release_event (
    tenant_id uuid NOT NULL,
    document_id uuid NOT NULL,
    version_no integer NOT NULL,
    actor uuid NOT NULL,
    request_key varchar(128) NOT NULL,
    action text NOT NULL CHECK (action IN ('SUBMIT','APPROVE','REJECT','PUBLISH','WITHDRAW')),
    valid_until timestamptz,
    occurred_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, actor, request_key),
    FOREIGN KEY (tenant_id, document_id, version_no) REFERENCES document_release,
    FOREIGN KEY (tenant_id, actor) REFERENCES account
);

ALTER TABLE document_release ENABLE ROW LEVEL SECURITY;
ALTER TABLE document_release FORCE ROW LEVEL SECURITY;
CREATE POLICY release_access ON document_release FOR ALL USING (
    EXISTS (SELECT FROM document d WHERE d.tenant_id = document_release.tenant_id
            AND d.id = document_release.document_id)
) WITH CHECK (
    EXISTS (SELECT FROM document d WHERE d.tenant_id = document_release.tenant_id
            AND d.id = document_release.document_id)
);
CREATE POLICY preserve_release ON document_release AS RESTRICTIVE FOR DELETE USING (false);
CREATE POLICY release_dispatch ON document_release FOR SELECT USING (
    current_setting('insurepulse.dispatch', true) = 'on'
);
ALTER TABLE release_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE release_event FORCE ROW LEVEL SECURITY;
CREATE POLICY event_read ON release_event FOR SELECT USING (
    tenant_id = nullif(current_setting('insurepulse.tenant_id', true), '')::uuid
    AND actor = nullif(current_setting('insurepulse.account_id', true), '')::uuid
);
CREATE POLICY event_create ON release_event FOR INSERT WITH CHECK (
    tenant_id = nullif(current_setting('insurepulse.tenant_id', true), '')::uuid
    AND actor = nullif(current_setting('insurepulse.account_id', true), '')::uuid
    AND EXISTS (SELECT FROM document d WHERE d.tenant_id = release_event.tenant_id
        AND d.id = release_event.document_id)
);

-- User-facing search and citation reads share this live, caller-bound gate.
CREATE VIEW published_version WITH (security_invoker = true) AS
SELECT v.tenant_id, d.base_id, v.document_id, v.version_no, v.filename, r.valid_from, r.valid_until
FROM document_version v
JOIN document_ingest i USING (tenant_id, document_id, version_no)
JOIN document_release r USING (tenant_id, document_id, version_no)
JOIN document d ON d.tenant_id = v.tenant_id AND d.id = v.document_id
WHERE i.state = 'PARSED' AND i.vector_state = 'VECTORIZED' AND i.search_state = 'READY'
  AND r.status = 'PUBLISHED' AND tstzrange(r.valid_from, r.valid_until, '[)') @> statement_timestamp();

-- Keep an active publication readable alongside a newer draft.
CREATE POLICY published_chunk ON document_chunk FOR SELECT USING (
    EXISTS (SELECT FROM published_version p WHERE p.tenant_id = document_chunk.tenant_id
        AND p.document_id = document_chunk.document_id AND p.version_no = document_chunk.version_no)
);
CREATE POLICY inactive_chunk ON document_chunk AS RESTRICTIVE FOR SELECT USING (
    NOT EXISTS (SELECT FROM document_release r WHERE r.tenant_id = document_chunk.tenant_id
        AND r.document_id = document_chunk.document_id AND r.version_no = document_chunk.version_no
        AND (r.status IN ('REJECTED','REPLACED','WITHDRAWN') OR r.valid_until <= statement_timestamp()))
);
