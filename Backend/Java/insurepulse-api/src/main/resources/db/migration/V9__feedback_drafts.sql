-- A draft is always private, even to the author's A1 manager.
CREATE VIEW feedback_writer WITH (security_invoker = true) AS
SELECT c.tenant_id, c.account_id, c.membership_id FROM current_reader c
WHERE EXISTS (
    SELECT FROM account_role r JOIN role_action a USING (tenant_id, role_code)
    WHERE r.tenant_id = c.tenant_id AND r.membership_id = c.membership_id
      AND a.action_code = 'followup.create'
      AND tstzrange(r.valid_from, r.valid_until, '[)') @> statement_timestamp()
);

CREATE TABLE feedback_customer (
    tenant_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    customer_ref text NOT NULL CHECK (customer_ref ~ '^CUST-[A-Z0-9]{4,8}$'),
    PRIMARY KEY (tenant_id, membership_id, customer_ref),
    FOREIGN KEY (tenant_id, membership_id) REFERENCES team_membership
);
ALTER TABLE feedback_customer ENABLE ROW LEVEL SECURITY;
ALTER TABLE feedback_customer FORCE ROW LEVEL SECURITY;
CREATE POLICY customer_read ON feedback_customer FOR SELECT USING (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM feedback_writer)
);
CREATE POLICY customer_seed ON feedback_customer FOR INSERT WITH CHECK (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM feedback_writer)
    AND EXISTS (SELECT FROM organization o WHERE o.tenant_id = feedback_customer.tenant_id
                AND o.code = 'insurepulse-local')
);

-- Edits append a snapshot. The predecessor FK keeps versions contiguous.
CREATE TABLE feedback_draft (
    tenant_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    draft_id uuid NOT NULL,
    version_no integer NOT NULL CHECK (version_no > 0),
    previous_version integer GENERATED ALWAYS AS (nullif(version_no - 1, 0)) STORED,
    request_id uuid NOT NULL,
    customer_ref text,
    product_code text CHECK (product_code IN ('CI', 'MEDICAL', 'LIFE', 'ACCIDENT')),
    raw_message text NOT NULL CHECK (char_length(raw_message) BETWEEN 1 AND 4000 AND raw_message ~ '[^[:space:]]'),
    next_action text CHECK (char_length(next_action) BETWEEN 1 AND 500 AND next_action ~ '[^[:space:]]'),
    saved_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, membership_id, draft_id, version_no),
    UNIQUE (tenant_id, membership_id, request_id),
    FOREIGN KEY (tenant_id, membership_id) REFERENCES team_membership,
    FOREIGN KEY (tenant_id, membership_id, customer_ref) REFERENCES feedback_customer,
    FOREIGN KEY (tenant_id, membership_id, draft_id, previous_version) REFERENCES feedback_draft
);
ALTER TABLE feedback_draft ENABLE ROW LEVEL SECURITY;
ALTER TABLE feedback_draft FORCE ROW LEVEL SECURITY;
CREATE POLICY draft_read ON feedback_draft FOR SELECT USING (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM feedback_writer)
);
CREATE POLICY draft_append ON feedback_draft FOR INSERT WITH CHECK (
    (tenant_id, membership_id) IN (SELECT tenant_id, membership_id FROM feedback_writer)
);
