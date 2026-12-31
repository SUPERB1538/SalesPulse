-- Private provenance only, never store the unconfirmed suggestion text.
CREATE TABLE feedback_suggestion_source (
    tenant_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    draft_id uuid NOT NULL,
    draft_version int NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    rule_version text NOT NULL,
    model_version text,
    generated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, membership_id, draft_id, draft_version, id),
    FOREIGN KEY (tenant_id, membership_id, draft_id, draft_version) REFERENCES feedback_draft
);
ALTER TABLE feedback_suggestion_source ENABLE ROW LEVEL SECURITY;
ALTER TABLE feedback_suggestion_source FORCE ROW LEVEL SECURITY;
CREATE POLICY source_read ON feedback_suggestion_source FOR SELECT USING (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM feedback_writer)
);
CREATE POLICY source_create ON feedback_suggestion_source FOR INSERT WITH CHECK (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM feedback_writer)
);

-- The feedback ID is also the stable source draft ID. Only one snapshot can be published.
CREATE TABLE feedback (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    membership_id uuid NOT NULL,
    draft_version int NOT NULL,
    customer_ref text,
    product_code text,
    raw_message text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    visibility text NOT NULL DEFAULT 'OWNER_MANAGER' CHECK (visibility = 'OWNER_MANAGER'),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, id, membership_id),
    UNIQUE (tenant_id, membership_id, id, draft_version),
    FOREIGN KEY (tenant_id, membership_id, id, draft_version) REFERENCES feedback_draft
);

CREATE TABLE feedback_acl (
    tenant_id uuid NOT NULL,
    feedback_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    reader_id uuid NOT NULL,
    relation text NOT NULL CHECK (relation IN ('OWNER','MANAGER')),
    PRIMARY KEY (tenant_id, feedback_id, relation),
    FOREIGN KEY (tenant_id, feedback_id, membership_id) REFERENCES feedback (tenant_id, id, membership_id),
    FOREIGN KEY (tenant_id, reader_id) REFERENCES team_membership,
    CHECK ((reader_id = membership_id) = (relation = 'OWNER'))
);
ALTER TABLE feedback_acl ENABLE ROW LEVEL SECURITY;
ALTER TABLE feedback_acl FORCE ROW LEVEL SECURITY;
CREATE POLICY acl_grant ON feedback_acl FOR INSERT WITH CHECK (
    EXISTS (SELECT FROM feedback_writer w JOIN team_membership m ON m.tenant_id = w.tenant_id AND m.id = w.membership_id
            WHERE w.tenant_id = feedback_acl.tenant_id AND w.membership_id = feedback_acl.membership_id
              AND (relation = 'OWNER' OR m.manager_membership_id = reader_id))
);
-- An old grant cannot outlive a transfer, disabled account or loss of A1.
CREATE POLICY acl_live ON feedback_acl FOR SELECT USING (
    EXISTS (
        SELECT FROM current_reader c
        JOIN team_membership m ON m.tenant_id = c.tenant_id AND m.team_id = c.team_id
        JOIN account a ON a.tenant_id = m.tenant_id AND a.id = m.account_id
        WHERE c.tenant_id = feedback_acl.tenant_id AND c.membership_id = reader_id
          AND m.id = feedback_acl.membership_id AND a.enabled
          AND tstzrange(m.valid_from, m.valid_until, '[)') @> statement_timestamp()
          AND (relation = 'OWNER' OR (c.scope_code = 'A1' AND m.manager_membership_id = c.membership_id))
    )
);
ALTER TABLE feedback ENABLE ROW LEVEL SECURITY;
ALTER TABLE feedback FORCE ROW LEVEL SECURITY;
CREATE POLICY feedback_visible ON feedback FOR SELECT USING (
    (tenant_id, id) IN (SELECT tenant_id, feedback_id FROM feedback_acl)
);
CREATE POLICY feedback_create ON feedback FOR INSERT WITH CHECK (
    EXISTS (SELECT FROM feedback_draft d WHERE d.tenant_id = feedback.tenant_id
            AND d.membership_id = feedback.membership_id AND d.draft_id = feedback.id
            AND d.version_no = feedback.draft_version AND d.raw_message = feedback.raw_message
            AND d.customer_ref IS NOT DISTINCT FROM feedback.customer_ref
            AND d.product_code IS NOT DISTINCT FROM feedback.product_code
            AND NOT EXISTS (SELECT FROM feedback_draft newer WHERE newer.draft_id = d.draft_id
                            AND newer.version_no > d.version_no))
);
CREATE VIEW open_feedback_draft WITH (security_invoker = true) AS
SELECT d.* FROM feedback_draft d WHERE NOT EXISTS (
    SELECT FROM feedback f WHERE f.tenant_id = d.tenant_id AND f.id = d.draft_id
);
CREATE POLICY draft_not_published ON feedback_draft AS RESTRICTIVE FOR INSERT WITH CHECK (
    NOT EXISTS (SELECT FROM feedback f WHERE f.tenant_id = feedback_draft.tenant_id AND f.id = feedback_draft.draft_id)
);

CREATE TABLE feedback_revision (
    tenant_id uuid NOT NULL,
    feedback_id uuid NOT NULL,
    revision_no int NOT NULL CHECK (revision_no >= 1),
    previous_revision int GENERATED ALWAYS AS (nullif(revision_no - 1, 0)) STORED,
    membership_id uuid NOT NULL,
    draft_version int NOT NULL,
    request_id uuid NOT NULL,
    suggestion_id uuid,
    summary text NOT NULL CHECK (length(summary) BETWEEN 1 AND 2000 AND btrim(summary) <> ''),
    customer_stage text CHECK (customer_stage IN ('LEAD','NEEDS_CONFIRMED','SOLUTION','PROPOSAL','APPLICATION','WON','LOST','ON_HOLD')),
    intent_level text CHECK (intent_level IN ('A','B','C','D')),
    objection_code text CHECK (objection_code IN ('PRICE','COVERAGE','EXCLUSION','TRUST','UNDERWRITING','SERVICE','COMPETITOR','OTHER')),
    next_action text CHECK (length(next_action) BETWEEN 1 AND 500 AND btrim(next_action) <> ''),
    due_at timestamptz CHECK (due_at IS NULL OR next_action IS NOT NULL),
    confirmed_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, feedback_id, revision_no),
    UNIQUE (tenant_id, membership_id, request_id),
    FOREIGN KEY (tenant_id, membership_id, feedback_id, draft_version) REFERENCES feedback (tenant_id, membership_id, id, draft_version),
    FOREIGN KEY (tenant_id, membership_id, feedback_id, draft_version, suggestion_id) REFERENCES feedback_suggestion_source,
    FOREIGN KEY (tenant_id, feedback_id, previous_revision) REFERENCES feedback_revision
);
ALTER TABLE feedback_revision ENABLE ROW LEVEL SECURITY;
ALTER TABLE feedback_revision FORCE ROW LEVEL SECURITY;
CREATE POLICY revision_visible ON feedback_revision FOR SELECT USING (
    (tenant_id, feedback_id) IN (SELECT tenant_id, id FROM feedback)
);
CREATE POLICY revision_create ON feedback_revision FOR INSERT WITH CHECK (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM feedback_writer)
    AND (tenant_id, feedback_id) IN (SELECT tenant_id, id FROM feedback)
);

CREATE TABLE feedback_audit (
    tenant_id uuid NOT NULL,
    feedback_id uuid NOT NULL,
    revision_no int NOT NULL,
    actor uuid NOT NULL,
    action text NOT NULL CHECK (action IN ('PUBLISH','REVISE')),
    occurred_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, feedback_id, revision_no),
    FOREIGN KEY (tenant_id, feedback_id, revision_no) REFERENCES feedback_revision,
    FOREIGN KEY (tenant_id, actor) REFERENCES account
);
CREATE TABLE feedback_outbox (
    tenant_id uuid NOT NULL,
    feedback_id uuid NOT NULL,
    revision_no int NOT NULL,
    event_id uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    state text NOT NULL DEFAULT 'PENDING' CHECK (state = 'PENDING'),
    PRIMARY KEY (tenant_id, feedback_id, revision_no),
    FOREIGN KEY (tenant_id, feedback_id, revision_no) REFERENCES feedback_revision
);
ALTER TABLE feedback_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE feedback_audit FORCE ROW LEVEL SECURITY;
ALTER TABLE feedback_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE feedback_outbox FORCE ROW LEVEL SECURITY;
CREATE POLICY audit_read ON feedback_audit FOR SELECT USING (
    (tenant_id, actor) IN (SELECT tenant_id, account_id FROM current_reader)
);
CREATE POLICY audit_log ON feedback_audit FOR INSERT WITH CHECK (
    (tenant_id, actor) IN (SELECT tenant_id, account_id FROM feedback_writer)
    AND (tenant_id, feedback_id) IN (SELECT tenant_id, feedback_id FROM feedback_acl WHERE relation = 'OWNER')
);
CREATE POLICY event_create ON feedback_outbox FOR INSERT WITH CHECK (
    (tenant_id, feedback_id) IN (SELECT tenant_id, feedback_id FROM feedback_acl WHERE relation = 'OWNER')
);
CREATE POLICY event_read ON feedback_outbox FOR SELECT USING (
    (tenant_id, feedback_id) IN (SELECT tenant_id, feedback_id FROM feedback_acl WHERE relation = 'OWNER')
);

-- Fail the whole transaction if either side effect fails. No payload text in the queue.
CREATE FUNCTION record_feedback_revision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO feedback_audit (tenant_id, feedback_id, revision_no, actor, action)
    VALUES (NEW.tenant_id, NEW.feedback_id, NEW.revision_no,
            current_setting('insurepulse.account_id')::uuid,
            CASE WHEN NEW.revision_no = 1 THEN 'PUBLISH' ELSE 'REVISE' END);
    INSERT INTO feedback_outbox (tenant_id, feedback_id, revision_no)
    VALUES (NEW.tenant_id, NEW.feedback_id, NEW.revision_no);
    RETURN NEW;
END;
$$;
CREATE TRIGGER feedback_events AFTER INSERT ON feedback_revision
FOR EACH ROW EXECUTE FUNCTION record_feedback_revision();
