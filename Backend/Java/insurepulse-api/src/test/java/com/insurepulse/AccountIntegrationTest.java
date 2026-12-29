package com.insurepulse;

import java.util.UUID;

import com.insurepulse.identity.AccountService;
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
class AccountIntegrationTest {
    @Autowired DSLContext sql;
    @Autowired AccountService accounts;

    private final UUID tenant = UUID.randomUUID();
    private final UUID team = UUID.randomUUID();
    private final UUID account = UUID.randomUUID();
    private final UUID membership = UUID.randomUUID();
    private final String issuer = "https://accounts.invalid/" + tenant;

    @BeforeEach
    void setup() {
        sql.execute("INSERT INTO organization (tenant_id, code, name) VALUES (?, ?, 'Test')",
                tenant, tenant.toString());
        UUID department = UUID.randomUUID();
        sql.execute("INSERT INTO department (tenant_id, id, code, name) VALUES (?, ?, 'D', 'Department')",
                tenant, department);
        sql.execute("INSERT INTO team (tenant_id, id, department_id, code, name) VALUES (?, ?, ?, 'T', 'Team')",
                tenant, team, department);
        sql.execute("INSERT INTO account (tenant_id, id, issuer, subject, display_name) VALUES (?, ?, ?, 'a', 'A')",
                tenant, account, issuer);
        sql.execute("""
                INSERT INTO team_membership (tenant_id, id, team_id, account_id, valid_from)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP - INTERVAL '1 day')
                """, tenant, membership, team, account);
        sql.execute("INSERT INTO role_template (tenant_id, code, name) VALUES (?, 'advisor', 'Advisor')", tenant);
    }

    @Test
    void checksIssuerSubjectAndEnabledStatus() {
        assertThat(accounts.findCurrent(issuer, "a").orElseThrow().accountId()).isEqualTo(account);
        assertThat(accounts.findCurrent("https://other.invalid", "a")).isEmpty();
        assertThat(accounts.findCurrent(issuer, "b")).isEmpty();
        sql.execute("UPDATE account SET enabled = false WHERE tenant_id = ?", tenant);
        assertThat(accounts.findCurrent(issuer, "a")).isEmpty();
    }

    @Test
    void resolvesRolesAndScopeIndependentlyAtTransactionTime() {
        sql.execute("""
                INSERT INTO account_role (tenant_id, membership_id, role_code, valid_from, valid_until)
                VALUES (?, ?, 'advisor', CURRENT_TIMESTAMP - INTERVAL '1 day', CURRENT_TIMESTAMP)
                """, tenant, membership);
        sql.execute("""
                INSERT INTO scope_grant (tenant_id, membership_id, scope_code, valid_from)
                VALUES (?, ?, 'A1', CURRENT_TIMESTAMP + INTERVAL '1 day')
                """, tenant, membership);
        var profile = accounts.findCurrent(issuer, "a").orElseThrow();
        assertThat(profile.roles()).isEmpty();
        assertThat(profile.scopeCode()).isNull();
        sql.execute("INSERT INTO account_role (tenant_id, membership_id, role_code) VALUES (?, ?, 'advisor')",
                tenant, membership);
        var assigned = accounts.findCurrent(issuer, "a").orElseThrow();
        assertThat(assigned.roles()).containsExactly("advisor");
        assertThat(assigned.scopeCode()).isNull();
    }

    @Test
    void transferKeepsHistoryWithoutCarryingOverAccess() {
        sql.execute("INSERT INTO scope_grant (tenant_id, membership_id, scope_code) VALUES (?, ?, 'A1')",
                tenant, membership);
        sql.execute("UPDATE team_membership SET valid_until = CURRENT_TIMESTAMP WHERE tenant_id = ?", tenant);
        assertThat(accounts.findCurrent(issuer, "a")).isEmpty();
        UUID other = UUID.randomUUID();
        sql.execute("""
                INSERT INTO team (tenant_id, id, department_id, code, name)
                SELECT tenant_id, ?, department_id, 'T2', 'Next' FROM team WHERE tenant_id = ?
                """, other, tenant);
        sql.execute("INSERT INTO team_membership (tenant_id, team_id, account_id) VALUES (?, ?, ?)",
                tenant, other, account);
        var moved = accounts.findCurrent(issuer, "a").orElseThrow();
        assertThat(moved.teamId()).isEqualTo(other);
        assertThat(moved.scopeCode()).isNull();
        assertThat(sql.fetchValue("SELECT count(*) FROM team_membership WHERE tenant_id = ?", tenant)).isEqualTo(2L);
    }

    @Test
    void rejectsDuplicateIdentity() {
        rejects("23505", "INSERT INTO account (tenant_id, issuer, subject, display_name) VALUES (?, ?, 'a', 'B')",
                tenant, issuer);
    }

    @Test
    void rejectsCrossTenantDepartment() {
        UUID other = UUID.randomUUID();
        sql.execute("INSERT INTO organization (tenant_id, code, name) VALUES (?, ?, 'Other')", other, other.toString());
        rejects("23503", """
                INSERT INTO team (tenant_id, department_id, code, name)
                SELECT ?, id, 'X', 'Other' FROM department WHERE tenant_id = ?
                """, other, tenant);
    }

    @Test
    void rejectsManagerFromAnotherTeam() {
        var otherTeam = UUID.randomUUID();
        var otherAccount = UUID.randomUUID();
        sql.execute("""
                INSERT INTO team (tenant_id, id, department_id, code, name)
                SELECT tenant_id, ?, department_id, 'T2', 'Other' FROM team WHERE tenant_id = ?
                """, otherTeam, tenant);
        sql.execute("INSERT INTO account (tenant_id, id, issuer, subject, display_name) VALUES (?, ?, ?, 'b', 'B')",
                tenant, otherAccount, issuer);
        rejects("23503", """
                INSERT INTO team_membership
                    (tenant_id, team_id, account_id, manager_membership_id, manager_account_id)
                VALUES (?, ?, ?, ?, ?)
                """, tenant, otherTeam, otherAccount, membership, account);
    }

    @Test
    void rejectsUnknownRole() {
        rejects("23503", "INSERT INTO account_role (tenant_id, membership_id, role_code) VALUES (?, ?, 'missing')",
                tenant, membership);
    }

    @Test
    void rejectsEmptyAuthorizationInterval() {
        rejects("23514", """
                INSERT INTO scope_grant (tenant_id, membership_id, scope_code, valid_until)
                VALUES (?, ?, 'A0', CURRENT_TIMESTAMP)
                """, tenant, membership);
    }

    @Test
    void rejectsSelfManagement() {
        rejects("23514", """
                UPDATE team_membership SET manager_membership_id = id, manager_account_id = account_id
                WHERE tenant_id = ?
                """, tenant);
    }

    @Test
    void rejectsOverlappingMembership() {
        rejects("23P01", "INSERT INTO team_membership (tenant_id, team_id, account_id) VALUES (?, ?, ?)",
                tenant, team, account);
    }

    @Test
    void rejectsOutOfScopeGrant() {
        rejects("23514", "INSERT INTO scope_grant (tenant_id, membership_id, scope_code) VALUES (?, ?, 'A4')",
                tenant, membership);
    }

    @Test
    void rejectsOverlappingScopes() {
        sql.execute("INSERT INTO scope_grant (tenant_id, membership_id, scope_code) VALUES (?, ?, 'A0')",
                tenant, membership);
        rejects("23P01", """
                INSERT INTO scope_grant (tenant_id, membership_id, scope_code, valid_from)
                VALUES (?, ?, 'A1', CURRENT_TIMESTAMP + INTERVAL '1 day')
                """, tenant, membership);
    }

    private void rejects(String state, String query, Object... parameters) {
        assertThatThrownBy(() -> sql.execute(query, parameters))
                .isInstanceOfSatisfying(DataAccessException.class, error -> assertThat(error.sqlState()).isEqualTo(state));
    }
}
