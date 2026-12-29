-- Parsing and vector indexing have independent progress. Existing PARSED rows
-- become eligible without re-scanning or rewriting immutable versions.
ALTER TABLE document_ingest
    ADD COLUMN vector_state text NOT NULL DEFAULT 'PENDING'
        CHECK (vector_state IN ('PENDING', 'EMBEDDING', 'VECTORIZED', 'SKIPPED', 'FAILED')),
    ADD COLUMN vector_lease uuid UNIQUE,
    ADD COLUMN vector_until timestamptz,
    ADD COLUMN vector_attempts integer NOT NULL DEFAULT 0 CHECK (vector_attempts >= 0),
    ADD COLUMN vector_after timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN vector_model text,
    ADD COLUMN vector_count integer CHECK (vector_count > 0),
    ADD COLUMN vectorized_at timestamptz,
    ADD CHECK (vector_state = 'PENDING' OR state = 'PARSED'),
    ADD CHECK ((vector_state = 'EMBEDDING') = (vector_lease IS NOT NULL)),
    ADD CHECK ((vector_lease IS NULL) = (vector_until IS NULL)),
    ADD CHECK ((vector_state = 'VECTORIZED') = (vectorized_at IS NOT NULL)),
    ADD CHECK ((vector_state = 'VECTORIZED') = (vector_count IS NOT NULL)),
    ADD CHECK ((vector_state = 'VECTORIZED') = (vector_model IS NOT NULL));

CREATE INDEX document_vector_pending ON document_ingest (vector_after, parsed_at)
    WHERE state = 'PARSED' AND vector_state IN ('PENDING', 'EMBEDDING');

CREATE TABLE document_chunk (
    tenant_id uuid NOT NULL,
    document_id uuid NOT NULL,
    version_no integer NOT NULL,
    ordinal integer NOT NULL CHECK (ordinal > 0),
    chunk_id text GENERATED ALWAYS AS
        (tenant_id::text || ':' || document_id::text || ':' || version_no::text || ':' || ordinal::text) STORED,
    page integer CHECK (page > 0),
    first_paragraph integer NOT NULL CHECK (first_paragraph > 0),
    last_paragraph integer NOT NULL CHECK (last_paragraph >= first_paragraph),
    start_offset integer NOT NULL CHECK (start_offset >= 0),
    end_offset integer NOT NULL CHECK (end_offset > 0),
    body text NOT NULL CHECK (length(body) BETWEEN 1 AND 512),
    PRIMARY KEY (tenant_id, document_id, version_no, ordinal),
    UNIQUE (chunk_id),
    FOREIGN KEY (tenant_id, document_id, version_no) REFERENCES document_ingest
);

-- Reuse live version RLS, including document deny rules and expiring memberships.
-- Never use a copy of yesterday's list of allowed accounts to release text.
ALTER TABLE document_chunk ENABLE ROW LEVEL SECURITY;
ALTER TABLE document_chunk FORCE ROW LEVEL SECURITY;
CREATE POLICY chunk_read ON document_chunk FOR SELECT USING (
    EXISTS (
        SELECT FROM document_version v JOIN document_ingest i USING (tenant_id, document_id, version_no)
        WHERE v.tenant_id = document_chunk.tenant_id AND v.document_id = document_chunk.document_id
          AND v.version_no = document_chunk.version_no AND i.vector_state = 'VECTORIZED'
          AND NOT EXISTS (SELECT FROM document_version n
              WHERE n.tenant_id = v.tenant_id AND n.document_id = v.document_id AND n.version_no > v.version_no)
    )
);
CREATE POLICY chunk_create ON document_chunk FOR INSERT WITH CHECK (
    current_setting('insurepulse.dispatch', true) = 'on'
    AND EXISTS (
        SELECT FROM document_version v JOIN document_ingest i USING (tenant_id, document_id, version_no)
        WHERE v.tenant_id = document_chunk.tenant_id AND v.document_id = document_chunk.document_id
          AND v.version_no = document_chunk.version_no AND i.vector_state = 'EMBEDDING'
          AND i.vector_lease::text = current_setting('insurepulse.vector_lease', true)
    )
);
