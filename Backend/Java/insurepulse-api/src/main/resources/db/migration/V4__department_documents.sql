-- One department library per tenant/department. A customer scope never grants library access.
CREATE TABLE knowledge_base (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    department_id uuid NOT NULL,
    name text NOT NULL CHECK (btrim(name) <> ''),
    classification text NOT NULL DEFAULT 'INTERNAL' CHECK (classification = 'INTERNAL'),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, department_id),
    FOREIGN KEY (tenant_id, department_id) REFERENCES department
);

CREATE TABLE knowledge_member (
    tenant_id uuid NOT NULL,
    base_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    can_upload boolean NOT NULL DEFAULT false,
    valid_from timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until timestamptz CHECK (valid_until > valid_from),
    PRIMARY KEY (tenant_id, base_id, membership_id),
    FOREIGN KEY (tenant_id, base_id) REFERENCES knowledge_base,
    FOREIGN KEY (tenant_id, membership_id) REFERENCES team_membership
);

CREATE VIEW knowledge_actor WITH (security_invoker = true) AS
SELECT a.tenant_id, a.id AS account_id, m.id AS membership_id, t.department_id,
       bool_or(ra.action_code = 'knowledge.upload') AS uploader
FROM account a
JOIN team_membership m ON m.tenant_id = a.tenant_id AND m.account_id = a.id
JOIN team t ON t.tenant_id = m.tenant_id AND t.id = m.team_id
JOIN account_role r ON r.tenant_id = a.tenant_id AND r.membership_id = m.id
JOIN role_action ra ON ra.tenant_id = a.tenant_id AND ra.role_code = r.role_code
WHERE a.tenant_id = nullif(current_setting('insurepulse.tenant_id', true), '')::uuid
  AND a.id = nullif(current_setting('insurepulse.account_id', true), '')::uuid
  AND a.enabled
  AND tstzrange(m.valid_from, m.valid_until, '[)') @> statement_timestamp()
  AND tstzrange(r.valid_from, r.valid_until, '[)') @> statement_timestamp()
GROUP BY a.tenant_id, a.id, m.id, t.department_id
HAVING bool_or(ra.action_code = 'knowledge.read');

CREATE VIEW knowledge_access WITH (security_invoker = true) AS
SELECT a.tenant_id, a.account_id, a.department_id, k.base_id,
       a.uploader AND k.can_upload AS can_upload
FROM knowledge_actor a JOIN knowledge_member k USING (tenant_id, membership_id)
WHERE tstzrange(k.valid_from, k.valid_until, '[)') @> statement_timestamp();

ALTER TABLE knowledge_base ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge_base FORCE ROW LEVEL SECURITY;
CREATE POLICY kb_read ON knowledge_base FOR SELECT USING (
    EXISTS (SELECT FROM knowledge_access x WHERE x.tenant_id = knowledge_base.tenant_id
            AND x.department_id = knowledge_base.department_id AND x.base_id = knowledge_base.id)
);
CREATE POLICY kb_provision ON knowledge_base FOR INSERT WITH CHECK (
    EXISTS (SELECT FROM knowledge_actor a WHERE a.tenant_id = knowledge_base.tenant_id
            AND a.department_id = knowledge_base.department_id AND a.uploader)
);

CREATE TABLE document (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    base_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, id),
    FOREIGN KEY (tenant_id, base_id) REFERENCES knowledge_base,
    FOREIGN KEY (tenant_id, owner_id) REFERENCES account
);
CREATE INDEX document_page ON document (tenant_id, base_id, id);

CREATE TABLE document_acl (
    tenant_id uuid NOT NULL,
    document_id uuid NOT NULL,
    account_id uuid NOT NULL,
    effect text NOT NULL CHECK (effect IN ('allow', 'deny')),
    valid_from timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until timestamptz CHECK (valid_until > valid_from),
    PRIMARY KEY (tenant_id, document_id, account_id, effect, valid_from),
    FOREIGN KEY (tenant_id, document_id) REFERENCES document,
    FOREIGN KEY (tenant_id, account_id) REFERENCES account
);

ALTER TABLE document ENABLE ROW LEVEL SECURITY;
ALTER TABLE document FORCE ROW LEVEL SECURITY;
CREATE POLICY document_read ON document FOR SELECT USING (
    EXISTS (
        SELECT FROM knowledge_base k JOIN knowledge_access x
            ON x.tenant_id = k.tenant_id AND x.base_id = k.id
        WHERE k.tenant_id = document.tenant_id AND k.id = document.base_id
          AND NOT EXISTS (SELECT FROM document_acl acl
              WHERE acl.tenant_id = k.tenant_id AND acl.document_id = document.id
                AND acl.account_id = x.account_id AND acl.effect = 'deny'
                AND tstzrange(acl.valid_from, acl.valid_until, '[)') @> statement_timestamp())
          AND (document.owner_id = x.account_id OR EXISTS (SELECT FROM document_acl acl
              WHERE acl.tenant_id = k.tenant_id AND acl.document_id = document.id
                AND acl.account_id = x.account_id AND acl.effect = 'allow'
                AND tstzrange(acl.valid_from, acl.valid_until, '[)') @> statement_timestamp()))
    )
);
CREATE POLICY document_create ON document FOR INSERT WITH CHECK (
    EXISTS (SELECT FROM knowledge_base k JOIN knowledge_access x
            ON x.tenant_id = k.tenant_id AND x.base_id = k.id
            WHERE k.tenant_id = document.tenant_id AND k.id = document.base_id
              AND x.account_id = document.owner_id AND x.can_upload)
);

-- Append-only content. A new draft never changes a published version.
CREATE TABLE document_version (
    tenant_id uuid NOT NULL,
    document_id uuid NOT NULL,
    version_no integer NOT NULL CHECK (version_no > 0),
    previous_no integer GENERATED ALWAYS AS (nullif(version_no - 1, 0)) STORED,
    uploaded_by uuid NOT NULL,
    uploaded_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    request_key varchar(128) NOT NULL CHECK (btrim(request_key) <> ''),
    filename varchar(180) NOT NULL CHECK (btrim(filename) <> ''),
    media_type text NOT NULL,
    size_bytes bigint NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    sha256 text NOT NULL CHECK (sha256 ~ '^[a-f0-9]{64}$'),
    bucket text NOT NULL,
    object_key text NOT NULL,
    PRIMARY KEY (tenant_id, document_id, version_no),
    UNIQUE (tenant_id, uploaded_by, request_key),
    UNIQUE (bucket, object_key),
    FOREIGN KEY (tenant_id, document_id) REFERENCES document,
    FOREIGN KEY (tenant_id, uploaded_by) REFERENCES account,
    FOREIGN KEY (tenant_id, document_id, previous_no) REFERENCES document_version
);

ALTER TABLE document_version ENABLE ROW LEVEL SECURITY;
ALTER TABLE document_version FORCE ROW LEVEL SECURITY;
CREATE POLICY version_read ON document_version FOR SELECT USING (
    EXISTS (SELECT FROM document d WHERE d.tenant_id = document_version.tenant_id
            AND d.id = document_version.document_id)
);
CREATE POLICY version_create ON document_version FOR INSERT WITH CHECK (
    EXISTS (SELECT FROM document d JOIN knowledge_access x
            ON x.tenant_id = d.tenant_id AND x.base_id = d.base_id
            WHERE d.tenant_id = document_version.tenant_id AND d.id = document_version.document_id
              AND x.can_upload AND x.account_id = d.owner_id AND x.account_id = document_version.uploaded_by)
);

-- No UPDATE or DELETE policies for documents or versions. Processing state lives separately.
CREATE TABLE document_ingest (
    tenant_id uuid NOT NULL,
    document_id uuid NOT NULL,
    version_no integer NOT NULL,
    state text NOT NULL DEFAULT 'PENDING_SCAN' CHECK (state IN ('PENDING_SCAN', 'REJECTED', 'SCANNED')),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, document_id, version_no),
    FOREIGN KEY (tenant_id, document_id, version_no) REFERENCES document_version
);
ALTER TABLE document_ingest ENABLE ROW LEVEL SECURITY;
ALTER TABLE document_ingest FORCE ROW LEVEL SECURITY;
CREATE POLICY ingest_read ON document_ingest FOR SELECT USING (
    EXISTS (SELECT FROM document_version v WHERE v.tenant_id = document_ingest.tenant_id
            AND v.document_id = document_ingest.document_id AND v.version_no = document_ingest.version_no)
);
CREATE POLICY ingest_enqueue ON document_ingest FOR INSERT WITH CHECK (
    state = 'PENDING_SCAN' AND EXISTS (
        SELECT FROM document_version v JOIN knowledge_access x
        ON x.tenant_id = v.tenant_id AND x.account_id = v.uploaded_by
        WHERE v.tenant_id = document_ingest.tenant_id AND v.document_id = document_ingest.document_id
          AND v.version_no = document_ingest.version_no AND x.can_upload)
);
