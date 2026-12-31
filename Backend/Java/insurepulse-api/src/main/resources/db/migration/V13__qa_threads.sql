-- Sessions are private even when a manager may read the author's feedback.
CREATE VIEW qa_actor WITH (security_invoker = true) AS
SELECT a.tenant_id, m.id AS membership_id, r.scope_code
FROM account a JOIN team_membership m ON m.tenant_id = a.tenant_id AND m.account_id = a.id
LEFT JOIN current_reader r ON r.tenant_id = m.tenant_id AND r.membership_id = m.id
WHERE a.tenant_id = nullif(current_setting('insurepulse.tenant_id', true), '')::uuid
  AND a.id = nullif(current_setting('insurepulse.account_id', true), '')::uuid
  AND a.enabled AND tstzrange(m.valid_from, m.valid_until, '[)') @> statement_timestamp();

CREATE TABLE qa_thread (
    tenant_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    request_id uuid NOT NULL,
    title text NOT NULL CHECK (length(btrim(title)) BETWEEN 1 AND 80),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, membership_id, id),
    UNIQUE (tenant_id, membership_id, request_id),
    FOREIGN KEY (tenant_id, membership_id) REFERENCES team_membership
);
CREATE INDEX qa_history ON qa_thread (tenant_id, membership_id, created_at DESC, id DESC);

-- V4 allows only one library per department and one current membership per account.
-- NULL is an explicit empty selection. A snapshot never grants read access.
CREATE TABLE qa_snapshot (
    tenant_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    thread_id uuid NOT NULL,
    version_no integer NOT NULL CHECK (version_no > 0),
    request_id uuid NOT NULL,
    base_id uuid,
    scope_code text CHECK (scope_code IN ('A0','A1')),
    saved_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, membership_id, thread_id, version_no),
    UNIQUE (tenant_id, membership_id, request_id),
    FOREIGN KEY (tenant_id, membership_id, thread_id) REFERENCES qa_thread,
    FOREIGN KEY (tenant_id, base_id) REFERENCES knowledge_base
);
CREATE INDEX qa_last_selection ON qa_snapshot (tenant_id, membership_id, saved_at DESC);

ALTER TABLE qa_thread ENABLE ROW LEVEL SECURITY;
ALTER TABLE qa_thread FORCE ROW LEVEL SECURITY;
CREATE POLICY qa_thread_read ON qa_thread FOR SELECT USING (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM qa_actor)
);
CREATE POLICY qa_thread_create ON qa_thread FOR INSERT WITH CHECK (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM qa_actor)
);
ALTER TABLE qa_snapshot ENABLE ROW LEVEL SECURITY;
ALTER TABLE qa_snapshot FORCE ROW LEVEL SECURITY;
CREATE POLICY qa_snapshot_read ON qa_snapshot FOR SELECT USING (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM qa_actor)
);
CREATE POLICY qa_snapshot_append ON qa_snapshot FOR INSERT WITH CHECK (
    EXISTS (SELECT FROM qa_actor a WHERE a.tenant_id = qa_snapshot.tenant_id
            AND a.membership_id = qa_snapshot.membership_id
            AND a.scope_code IS NOT DISTINCT FROM qa_snapshot.scope_code)
    AND (base_id IS NULL OR (tenant_id, base_id) IN (SELECT tenant_id, id FROM knowledge_base))
);

-- Intersect only the newest selection with live RLS. Never fall back to an older version.
CREATE VIEW qa_current_scope WITH (security_invoker = true) AS
SELECT t.id, t.title, s.version_no, b.id AS base_id, a.scope_code,
       (s.base_id IS DISTINCT FROM b.id OR s.scope_code IS DISTINCT FROM a.scope_code) AS scope_changed
FROM qa_thread t JOIN qa_actor a USING (tenant_id, membership_id)
JOIN LATERAL (
    SELECT version_no, base_id, scope_code FROM qa_snapshot
    WHERE tenant_id = t.tenant_id AND membership_id = t.membership_id AND thread_id = t.id
    ORDER BY version_no DESC LIMIT 1
) s ON true
LEFT JOIN knowledge_base b ON b.tenant_id = t.tenant_id AND b.id = s.base_id;
