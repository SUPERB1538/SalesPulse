-- Synthetic read-only examples for W2. No customer data or draft workflow.
CREATE TABLE access_record (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    owner_membership_id uuid NOT NULL,
    title text NOT NULL CHECK (btrim(title) <> ''),
    detail text NOT NULL CHECK (btrim(detail) <> ''),
    PRIMARY KEY (tenant_id, id),
    FOREIGN KEY (tenant_id, owner_membership_id) REFERENCES team_membership
);

-- An explicit allow can share one object, never the rest of the owner's team.
CREATE TABLE acl_binding (
    tenant_id uuid NOT NULL,
    record_id uuid NOT NULL,
    account_id uuid NOT NULL,
    effect text NOT NULL CHECK (effect IN ('allow', 'deny')),
    valid_from timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until timestamptz,
    CHECK (valid_until > valid_from),
    PRIMARY KEY (tenant_id, record_id, account_id, effect, valid_from),
    FOREIGN KEY (tenant_id, record_id) REFERENCES access_record,
    FOREIGN KEY (tenant_id, account_id) REFERENCES account
);

-- Resolve permissions from live data for each statement. Missing or reset settings match no row.
CREATE VIEW current_reader WITH (security_invoker = true) AS
SELECT a.tenant_id, a.id AS account_id, m.id AS membership_id, m.team_id, s.scope_code
FROM account a
JOIN team_membership m ON m.tenant_id = a.tenant_id AND m.account_id = a.id
JOIN scope_grant s ON s.tenant_id = a.tenant_id AND s.membership_id = m.id
WHERE a.tenant_id = nullif(current_setting('insurepulse.tenant_id', true), '')::uuid
  AND a.id = nullif(current_setting('insurepulse.account_id', true), '')::uuid
  AND a.enabled
  AND tstzrange(m.valid_from, m.valid_until, '[)') @> statement_timestamp()
  AND tstzrange(s.valid_from, s.valid_until, '[)') @> statement_timestamp()
  AND EXISTS (
      SELECT 1 FROM account_role r
      JOIN role_action ra ON ra.tenant_id = r.tenant_id AND ra.role_code = r.role_code
      WHERE r.tenant_id = a.tenant_id AND r.membership_id = m.id
        AND ra.action_code = 'followup.read'
        AND tstzrange(r.valid_from, r.valid_until, '[)') @> statement_timestamp()
  );

ALTER TABLE access_record ENABLE ROW LEVEL SECURITY;
ALTER TABLE access_record FORCE ROW LEVEL SECURITY;

CREATE POLICY record_read ON access_record FOR SELECT USING (
    EXISTS (
        SELECT 1 FROM current_reader actor
        JOIN team_membership owner ON owner.tenant_id = actor.tenant_id
        JOIN account owner_account ON owner_account.tenant_id = owner.tenant_id
                                  AND owner_account.id = owner.account_id
        WHERE actor.tenant_id = access_record.tenant_id
          AND owner.id = access_record.owner_membership_id
          AND owner_account.enabled
          AND tstzrange(owner.valid_from, owner.valid_until, '[)') @> statement_timestamp()
          AND NOT EXISTS (
              SELECT 1 FROM acl_binding acl
              WHERE acl.tenant_id = actor.tenant_id AND acl.record_id = access_record.id
                AND acl.account_id = actor.account_id AND acl.effect = 'deny'
                AND tstzrange(acl.valid_from, acl.valid_until, '[)') @> statement_timestamp()
          )
          AND (
              owner.id = actor.membership_id
              OR (actor.scope_code = 'A1' AND owner.team_id = actor.team_id
                  AND owner.manager_membership_id = actor.membership_id)
              OR EXISTS (
                  SELECT 1 FROM acl_binding acl
                  WHERE acl.tenant_id = actor.tenant_id AND acl.record_id = access_record.id
                    AND acl.account_id = actor.account_id AND acl.effect = 'allow'
                    AND tstzrange(acl.valid_from, acl.valid_until, '[)') @> statement_timestamp()
              )
          )
    )
);

-- The local fixture runs as each owner. No API writes are exposed for these examples.
CREATE POLICY record_insert ON access_record FOR INSERT WITH CHECK (
    EXISTS (
        SELECT 1 FROM current_reader actor
        JOIN account_role r ON r.tenant_id = actor.tenant_id AND r.membership_id = actor.membership_id
        JOIN role_action ra ON ra.tenant_id = r.tenant_id AND ra.role_code = r.role_code
        WHERE actor.tenant_id = access_record.tenant_id
          AND actor.membership_id = access_record.owner_membership_id
          AND ra.action_code = 'followup.create'
          AND tstzrange(r.valid_from, r.valid_until, '[)') @> statement_timestamp()
    )
);
