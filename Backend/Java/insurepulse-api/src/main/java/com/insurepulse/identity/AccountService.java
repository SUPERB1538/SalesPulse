package com.insurepulse.identity;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AccountService {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(requiredProperties = {"accountId", "displayName", "tenantId", "organization", "departmentId",
            "department", "teamId", "team", "roles"})
    public record AccountProfile(
            UUID accountId, String displayName, UUID tenantId, String organization,
            UUID departmentId, String department, UUID teamId, String team,
            @Schema(description = "无有效直属主管时省略") UUID managerAccountId,
            List<String> roles,
            @Schema(description = "当前数据范围，未授权时省略") String scopeCode) {}

    private final DSLContext sql;

    public AccountService(DSLContext sql) {
        this.sql = sql;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AccountProfile activate(String issuer, String subject) {
        var account = findCurrent(issuer, subject)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        bind(sql, account.tenantId(), account.accountId());
        return account;
    }

    // Both settings expire at commit or rollback, before Hikari reuses the connection.
    public static void bind(DSLContext sql, UUID tenantId, UUID accountId) {
        sql.fetchOne("""
                SELECT set_config('insurepulse.tenant_id', ?, true),
                       set_config('insurepulse.account_id', ?, true)
                """, tenantId.toString(), accountId.toString());
    }

    @Transactional(readOnly = true)
    public Optional<AccountProfile> findCurrent(String issuer, String subject) {
        return sql.fetchOptional("""
                SELECT a.id, a.display_name, a.tenant_id, o.name AS organization,
                       d.id AS department_id, d.name AS department, t.id AS team_id, t.name AS team,
                       manager.id AS manager_id, s.scope_code,
                       ARRAY(SELECT r.role_code FROM account_role r
                             WHERE r.tenant_id = a.tenant_id AND r.membership_id = m.id
                               AND tstzrange(r.valid_from, r.valid_until, '[)') @> CURRENT_TIMESTAMP
                             ORDER BY r.role_code) AS roles
                FROM account a
                JOIN organization o ON o.tenant_id = a.tenant_id
                JOIN team_membership m ON m.tenant_id = a.tenant_id AND m.account_id = a.id
                JOIN team t ON t.tenant_id = m.tenant_id AND t.id = m.team_id
                JOIN department d ON d.tenant_id = t.tenant_id AND d.id = t.department_id
                LEFT JOIN team_membership lead ON lead.tenant_id = m.tenant_id
                     AND lead.id = m.manager_membership_id AND lead.team_id = m.team_id
                     AND tstzrange(lead.valid_from, lead.valid_until, '[)') @> CURRENT_TIMESTAMP
                LEFT JOIN account manager ON manager.tenant_id = lead.tenant_id
                     AND manager.id = lead.account_id AND manager.enabled
                LEFT JOIN scope_grant s ON s.tenant_id = a.tenant_id AND s.membership_id = m.id
                     AND tstzrange(s.valid_from, s.valid_until, '[)') @> CURRENT_TIMESTAMP
                WHERE a.issuer = ? AND a.subject = ? AND a.enabled
                  AND tstzrange(m.valid_from, m.valid_until, '[)') @> CURRENT_TIMESTAMP
                """, issuer, subject).map(row -> new AccountProfile(
                row.get("id", UUID.class), row.get("display_name", String.class),
                row.get("tenant_id", UUID.class), row.get("organization", String.class),
                row.get("department_id", UUID.class), row.get("department", String.class),
                row.get("team_id", UUID.class), row.get("team", String.class),
                row.get("manager_id", UUID.class), Arrays.asList(row.get("roles", String[].class)),
                row.get("scope_code", String.class)));
    }
}
