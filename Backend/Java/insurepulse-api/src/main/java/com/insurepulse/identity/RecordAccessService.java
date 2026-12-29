package com.insurepulse.identity;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class RecordAccessService {
    @Schema(requiredProperties = {"id", "title", "owner"})
    public record Summary(UUID id, String title, String owner) {}

    @Schema(requiredProperties = {"id", "title", "owner", "detail"})
    public record Detail(UUID id, String title, String owner, String detail) {}

    private static final String FROM_RECORD = """
            FROM access_record r
            JOIN team_membership m ON m.tenant_id = r.tenant_id AND m.id = r.owner_membership_id
            JOIN account a ON a.tenant_id = m.tenant_id AND a.id = m.account_id
            """;

    private final DSLContext sql;
    private final AccountService accounts;

    public RecordAccessService(DSLContext sql, AccountService accounts) {
        this.sql = sql;
        this.accounts = accounts;
    }

    private void authenticate(String issuer, String subject) {
        var account = accounts.findCurrent(issuer, subject)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        bind(sql, account.tenantId(), account.accountId());
    }

    // Both settings expire at commit or rollback, before Hikari reuses the connection.
    static void bind(DSLContext sql, UUID tenantId, UUID accountId) {
        sql.fetchOne("""
                SELECT set_config('insurepulse.tenant_id', ?, true),
                       set_config('insurepulse.account_id', ?, true)
                """, tenantId.toString(), accountId.toString());
    }

    public List<Summary> list(String issuer, String subject) {
        authenticate(issuer, subject);
        return sql.fetch("SELECT r.id, r.title, a.display_name " + FROM_RECORD + " ORDER BY a.display_name, r.id")
                .into(Summary.class);
    }

    public Detail detail(String issuer, String subject, UUID id) {
        authenticate(issuer, subject);
        return sql.fetchOptional("SELECT r.id, r.title, a.display_name, r.detail " + FROM_RECORD + " WHERE r.id = ?", id)
                .map(row -> row.into(Detail.class))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
