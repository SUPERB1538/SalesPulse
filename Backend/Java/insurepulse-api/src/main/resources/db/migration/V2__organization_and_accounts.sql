-- One organization is the tenant boundary. Composite FKs keep every link inside it.
CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA insurepulse;

CREATE TABLE organization (
    tenant_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code text NOT NULL UNIQUE CHECK (btrim(code) <> ''),
    name text NOT NULL CHECK (btrim(name) <> '')
);

CREATE TABLE department (
    tenant_id uuid NOT NULL REFERENCES organization,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    code text NOT NULL CHECK (btrim(code) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, code)
);

CREATE TABLE team (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    department_id uuid NOT NULL,
    code text NOT NULL CHECK (btrim(code) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, department_id, code),
    FOREIGN KEY (tenant_id, department_id) REFERENCES department
);

-- The API has no caller-selected tenant. A verified identity resolves to at most one account.
CREATE TABLE account (
    tenant_id uuid NOT NULL REFERENCES organization,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    issuer text NOT NULL CHECK (btrim(issuer) <> ''),
    subject text NOT NULL CHECK (btrim(subject) <> ''),
    display_name text NOT NULL CHECK (btrim(display_name) <> ''),
    enabled boolean NOT NULL DEFAULT true,
    PRIMARY KEY (tenant_id, id),
    UNIQUE (issuer, subject)
);

-- Close the old [from, until) interval before recording a transfer.
CREATE TABLE team_membership (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    team_id uuid NOT NULL,
    account_id uuid NOT NULL,
    manager_membership_id uuid,
    manager_account_id uuid,
    valid_from timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until timestamptz,
    PRIMARY KEY (tenant_id, id),
    FOREIGN KEY (tenant_id, team_id) REFERENCES team,
    FOREIGN KEY (tenant_id, account_id) REFERENCES account,
    UNIQUE (tenant_id, team_id, id, account_id),
    FOREIGN KEY (tenant_id, team_id, manager_membership_id, manager_account_id)
        REFERENCES team_membership (tenant_id, team_id, id, account_id),
    CHECK ((manager_membership_id IS NULL) = (manager_account_id IS NULL)),
    CHECK (manager_account_id <> account_id),
    CHECK (valid_until > valid_from),
    EXCLUDE USING gist (tenant_id WITH =, account_id WITH =,
        tstzrange(valid_from, valid_until, '[)') WITH &&)
);
CREATE INDEX membership_manager_idx ON team_membership (tenant_id, manager_membership_id);

CREATE TABLE role_template (
    tenant_id uuid NOT NULL REFERENCES organization,
    code text NOT NULL CHECK (btrim(code) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    PRIMARY KEY (tenant_id, code)
);

CREATE TABLE role_action (
    tenant_id uuid NOT NULL,
    role_code text NOT NULL,
    action_code text NOT NULL CHECK (btrim(action_code) <> ''),
    PRIMARY KEY (tenant_id, role_code, action_code),
    FOREIGN KEY (tenant_id, role_code) REFERENCES role_template
);

-- A transfer ends the effect of grants tied to the former membership.
CREATE TABLE account_role (
    tenant_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    role_code text NOT NULL,
    valid_from timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until timestamptz,
    PRIMARY KEY (tenant_id, membership_id, role_code, valid_from),
    FOREIGN KEY (tenant_id, membership_id) REFERENCES team_membership,
    FOREIGN KEY (tenant_id, role_code) REFERENCES role_template,
    CHECK (valid_until > valid_from),
    EXCLUDE USING gist (tenant_id WITH =, membership_id WITH =, role_code WITH =,
        tstzrange(valid_from, valid_until, '[)') WITH &&)
);

-- No active grant means no customer scope. A1 is limited to this membership's direct reports.
CREATE TABLE scope_grant (
    tenant_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    scope_code text NOT NULL CHECK (scope_code IN ('A0', 'A1')),
    valid_from timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until timestamptz,
    PRIMARY KEY (tenant_id, membership_id, valid_from),
    FOREIGN KEY (tenant_id, membership_id) REFERENCES team_membership,
    CHECK (valid_until > valid_from),
    EXCLUDE USING gist (tenant_id WITH =, membership_id WITH =,
        tstzrange(valid_from, valid_until, '[)') WITH &&)
);
