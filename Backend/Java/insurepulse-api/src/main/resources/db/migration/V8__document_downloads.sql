-- Require the download action in addition to the current publication and live ACL.
CREATE VIEW downloadable_version WITH (security_invoker = true) AS
SELECT p.tenant_id, p.base_id, p.document_id, p.version_no, p.filename,
       v.bucket, v.object_key, v.size_bytes, v.sha256
FROM published_version p JOIN document_version v USING (tenant_id, document_id, version_no)
WHERE EXISTS (
    SELECT FROM knowledge_actor a
    JOIN account_role r USING (tenant_id, membership_id)
    JOIN role_action ra USING (tenant_id, role_code)
    WHERE a.tenant_id = p.tenant_id AND ra.action_code = 'knowledge.download'
      AND tstzrange(r.valid_from, r.valid_until, '[)') @> statement_timestamp()
);

-- Upgrade only the existing local demo role.
INSERT INTO role_action (tenant_id, role_code, action_code)
SELECT t.tenant_id, t.code, 'knowledge.download'
FROM role_template t JOIN organization o USING (tenant_id)
WHERE o.code = 'insurepulse-local' AND t.code = 'team_lead'
ON CONFLICT DO NOTHING;

-- Requested coordinates may not exist. Never look them up to log a denial.
CREATE TABLE document_download_event (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    actor uuid NOT NULL,
    requested_base uuid NOT NULL,
    requested_document uuid NOT NULL,
    requested_version integer NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('AUTHORIZED', 'DENIED', 'UNAVAILABLE', 'CORRUPT')),
    sha256 text,
    occurred_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    FOREIGN KEY (tenant_id, actor) REFERENCES account,
    CHECK ((outcome = 'AUTHORIZED') = (sha256 IS NOT NULL))
);
ALTER TABLE document_download_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE document_download_event FORCE ROW LEVEL SECURITY;
CREATE POLICY download_event_insert ON document_download_event FOR INSERT WITH CHECK (
    tenant_id = nullif(current_setting('insurepulse.tenant_id', true), '')::uuid
    AND actor = nullif(current_setting('insurepulse.account_id', true), '')::uuid
);
CREATE POLICY download_event_read ON document_download_event FOR SELECT USING (
    tenant_id = nullif(current_setting('insurepulse.tenant_id', true), '')::uuid
    AND actor = nullif(current_setting('insurepulse.account_id', true), '')::uuid
);
