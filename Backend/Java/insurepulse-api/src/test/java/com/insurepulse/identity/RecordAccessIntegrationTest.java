package com.insurepulse.identity;

import java.util.List;
import java.util.UUID;

import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "AI_PORT=1")
@EnabledIfEnvironmentVariable(named = "INSUREPULSE_INTEGRATION_TESTS", matches = "true")
@Transactional
class RecordAccessIntegrationTest {
    @Autowired DSLContext sql;
    @Autowired RecordAccessService service;
    private final UUID tenant = UUID.randomUUID();
    private final UUID team = UUID.randomUUID();
    private final String issuer = "https://rls.invalid/" + tenant;
    private UUID a, b, lead, admin;

    @BeforeEach
    void directory() {
        sql.execute("INSERT INTO organization (tenant_id, code, name) VALUES (?, ?, 'Test')", tenant, tenant.toString());
        sql.execute("INSERT INTO department (tenant_id, id, code, name) VALUES (?, ?, 'd', 'Dept')", tenant, team);
        sql.execute("INSERT INTO team (tenant_id, id, department_id, code, name) VALUES (?, ?, ?, 't', 'Team')",
                tenant, team, team);
        sql.execute("INSERT INTO role_template VALUES (?, 'sales', 'Sales')", tenant);
        sql.execute("INSERT INTO role_action VALUES (?, 'sales', 'followup.read'), (?, 'sales', 'followup.create')",
                tenant, tenant);
        lead = member("lead", null, "A1");
        a = member("a", lead, "A0");
        b = member("b", lead, "A0");
        admin = member("admin", null, null);
        record(a);
        record(b);
        record(member("peer", null, "A0"));
        sql.fetchOne("SELECT set_config('insurepulse.account_id', '', true)");
    }

    private UUID member(String name, UUID manager, String scope) {
        UUID id = UUID.randomUUID();
        sql.execute("INSERT INTO account (tenant_id, id, issuer, subject, display_name) VALUES (?, ?, ?, ?, ?)",
                tenant, id, issuer, name, name);
        sql.execute("""
                INSERT INTO team_membership (tenant_id, id, team_id, account_id, manager_account_id, manager_membership_id)
                VALUES (?, ?, ?, ?, ?, ?)
                """, tenant, id, team, id, manager, manager);
        sql.execute("INSERT INTO account_role (tenant_id, membership_id, role_code) VALUES (?, ?, 'sales')", tenant, id);
        if (scope != null) {
            sql.execute("INSERT INTO scope_grant (tenant_id, membership_id, scope_code) VALUES (?, ?, ?)",
                    tenant, id, scope);
        }
        return id;
    }

    private void record(UUID id) {
        RecordAccessService.bind(sql, tenant, id);
        sql.execute("""
                INSERT INTO access_record (tenant_id, id, owner_membership_id, title, detail)
                VALUES (?, ?, ?, 'Example', 'Private')
                """, tenant, id, id);
    }

    private List<UUID> visible(UUID actor) {
        RecordAccessService.bind(sql, tenant, actor);
        return sql.fetch("SELECT id FROM access_record").getValues(0, UUID.class);
    }

    private void acl(UUID actor, String effect) {
        sql.execute("INSERT INTO acl_binding (tenant_id, record_id, account_id, effect) VALUES (?, ?, ?, ?)",
                tenant, a, actor, effect);
    }

    @Test
    void rawSqlEnforcesTenantOwnerAndDirectManager() {
        assertThat(sql.fetch("SELECT * FROM access_record")).isEmpty();
        assertThat(visible(a)).containsExactly(a);
        assertThat(visible(b)).containsExactly(b);
        assertThat(visible(lead)).containsExactlyInAnyOrder(a, b);
        assertThat(visible(admin)).isEmpty();
        RecordAccessService.bind(sql, UUID.randomUUID(), lead);
        assertThat(sql.fetch("SELECT * FROM access_record")).isEmpty();
    }

    @Test
    void shareIsObjectSpecificAndDenyWinsEvenForOwnerAndManager() {
        acl(b, "allow");
        acl(admin, "allow");
        assertThat(visible(b)).containsExactlyInAnyOrder(a, b);
        assertThat(visible(admin)).isEmpty();
        acl(b, "deny");
        acl(a, "deny");
        acl(lead, "deny");
        assertThat(visible(b)).containsExactly(b);
        assertThat(visible(a)).isEmpty();
        assertThat(visible(lead)).containsExactly(b);
    }

    @Test
    void ignoresExpiredAndFutureGrants() {
        sql.execute("""
                INSERT INTO acl_binding (tenant_id, record_id, account_id, effect, valid_from, valid_until)
                VALUES (?, ?, ?, 'allow', now() - interval '1 day', now()),
                       (?, ?, ?, 'deny', now() + interval '1 day', null)
                """, tenant, a, b, tenant, a, a);
        assertThat(visible(b)).containsExactly(b);
        assertThat(visible(a)).containsExactly(a);
    }

    @Test
    void rechecksCurrentRoleAndAccountBeforeReading() {
        assertThat(service.list(issuer, "lead")).hasSize(2);
        sql.execute("UPDATE account SET enabled = false WHERE tenant_id = ? AND id = ?", tenant, a);
        assertThat(visible(lead)).containsExactly(b);
        sql.execute("DELETE FROM role_action WHERE tenant_id = ? AND action_code = 'followup.read'", tenant);
        assertThat(visible(lead)).isEmpty();
    }

    @Test
    void noWritesOnBehalfOfAnotherAccount() {
        RecordAccessService.bind(sql, tenant, a);
        assertThatThrownBy(() -> sql.execute("""
                INSERT INTO access_record (tenant_id, owner_membership_id, title, detail)
                VALUES (?, ?, 'Other', 'Other')
                """, tenant, b)).isInstanceOfSatisfying(DataAccessException.class,
                        error -> assertThat(error.sqlState()).isEqualTo("42501"));
    }

    @Test
    void contextDoesNotSurviveRollbackOnTheSameConnection() {
        sql.execute("SAVEPOINT before_identity");
        assertThat(service.detail(issuer, "a", a).detail()).isEqualTo("Private");
        sql.execute("ROLLBACK TO SAVEPOINT before_identity");
        assertThat(sql.fetch("SELECT * FROM access_record")).isEmpty();
    }
}
