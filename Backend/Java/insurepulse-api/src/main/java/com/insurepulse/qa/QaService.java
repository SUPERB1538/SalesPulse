package com.insurepulse.qa;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.insurepulse.identity.AccountService;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class QaService {
    @Schema(requiredProperties = {"title"})
    public record NewThread(@Schema(maxLength = 80) String title) {
        @JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            throw new IllegalArgumentException("Unsupported thread field");
        }
    }

    @Schema(requiredProperties = {"baseVersion", "baseIds"})
    public record Bindings(int baseVersion, List<UUID> baseIds) {
        @JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            throw new IllegalArgumentException("Unsupported binding field");
        }
    }

    @Schema(requiredProperties = {"id", "name", "publishedCount"})
    public record QaLibrary(UUID id, String name, long publishedCount) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(requiredProperties = {"libraries", "checkedAt"})
    public record QaScope(String scopeCode, List<QaLibrary> libraries, OffsetDateTime checkedAt) {}

    @Schema(requiredProperties = {"id", "title", "version", "baseIds", "scopeChanged", "scope"})
    public record QaThread(UUID id, String title, int version, List<UUID> baseIds,
                           boolean scopeChanged, QaScope scope) {}

    @Schema(requiredProperties = {"id", "title", "createdAt"})
    public record QaSummary(UUID id, String title, OffsetDateTime createdAt) {}

    private final DSLContext sql;
    private final AccountService accounts;

    QaService(DSLContext sql, AccountService accounts) {
        this.sql = sql;
        this.accounts = accounts;
    }

    public QaScope scope(String issuer, String subject) {
        accounts.activate(issuer, subject);
        return scopeOf(readScope(null));
    }

    // One statement fixes the authorization time for the current membership, selection and visible files.
    // The single-department MVP has at most one visible library (V4).
    private org.jooq.Record readScope(UUID id) {
        return sql.fetchOptional("""
                SELECT a.scope_code, statement_timestamp() AS checked_at, s.title, s.version_no,
                       s.base_id, s.scope_changed, k.id AS library_id, k.name,
                       (SELECT count(*) FROM published_version p
                        WHERE p.tenant_id = k.tenant_id AND p.base_id = k.id) AS published_count
                FROM qa_actor a
                LEFT JOIN knowledge_base k ON k.tenant_id = a.tenant_id
                LEFT JOIN qa_current_scope s ON s.id = ?::uuid
                WHERE ?::uuid IS NULL OR s.id IS NOT NULL
                """, id, id).orElseThrow(() -> new ResponseStatusException(
                        id == null ? HttpStatus.FORBIDDEN : HttpStatus.NOT_FOUND));
    }

    private static QaScope scopeOf(org.jooq.Record row) {
        UUID library = row.get("library_id", UUID.class);
        return new QaScope(row.get("scope_code", String.class),
                library == null ? List.of() : List.of(new QaLibrary(library, row.get("name", String.class),
                        row.get("published_count", Long.class))), row.get("checked_at", OffsetDateTime.class));
    }

    public List<QaSummary> list(String issuer, String subject, UUID before) {
        accounts.activate(issuer, subject);
        return sql.fetch("""
                SELECT id, title, created_at FROM qa_thread
                WHERE ?::uuid IS NULL OR (created_at, id) < (SELECT created_at, id FROM qa_thread WHERE id = ?)
                ORDER BY created_at DESC, id DESC LIMIT 20
                """, before, before).into(QaSummary.class);
    }

    public QaThread get(String issuer, String subject, UUID id) {
        accounts.activate(issuer, subject);
        return detail(id);
    }

    private QaThread detail(UUID id) {
        var row = readScope(id);
        UUID base = row.get("base_id", UUID.class);
        return new QaThread(id, row.get("title", String.class), row.get("version_no", Integer.class),
                base == null ? List.of() : List.of(base), row.get("scope_changed", Boolean.class), scopeOf(row));
    }

    @Transactional
    public QaThread create(String issuer, String subject, UUID key, NewThread request) {
        accounts.activate(issuer, subject);
        String title = request.title() == null ? "" : request.title().strip();
        if (title.isEmpty() || title.codePointCount(0, title.length()) > 80
                || title.codePoints().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var created = sql.fetchOptional("""
                INSERT INTO qa_thread (tenant_id, membership_id, request_id, title)
                SELECT tenant_id, membership_id, ?, ? FROM qa_actor
                ON CONFLICT DO NOTHING RETURNING id
                """, key, title);
        if (created.isEmpty()) {
            UUID id = sql.fetchOptional("SELECT id FROM qa_thread WHERE request_id = ? AND title = ?", key, title)
                    .map(r -> r.get(0, UUID.class)).orElseThrow(QaService::conflict);
            return detail(id);
        }
        UUID id = created.get().get(0, UUID.class);
        // Apply authorization after LIMIT: an expired selection must not revive an older binding.
        int inserted = sql.execute("""
                INSERT INTO qa_snapshot (tenant_id, membership_id, thread_id, version_no, request_id, base_id, scope_code)
                SELECT a.tenant_id, a.membership_id, ?, 1, ?, b.id, a.scope_code
                FROM qa_actor a LEFT JOIN knowledge_base b ON b.tenant_id = a.tenant_id
                  AND b.id = (SELECT base_id FROM qa_snapshot ORDER BY saved_at DESC, version_no DESC LIMIT 1)
                ON CONFLICT DO NOTHING
                """, id, key);
        if (inserted != 1) throw conflict();
        return detail(id);
    }

    @Transactional
    public QaThread bind(String issuer, String subject, UUID id, UUID key, Bindings input) {
        accounts.activate(issuer, subject);
        if (input.baseVersion() < 1 || input.baseVersion() == Integer.MAX_VALUE || input.baseIds() == null
                || input.baseIds().size() > 1 || input.baseIds().stream().anyMatch(Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        UUID base = input.baseIds().isEmpty() ? null : input.baseIds().get(0);
        var current = sql.fetchOptional("SELECT version_no FROM qa_current_scope WHERE id = ?", id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (base != null && sql.fetchOptional("SELECT 1 FROM knowledge_base WHERE id = ?", base).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        int next = input.baseVersion() + 1;
        if (current.get(0, Integer.class) == input.baseVersion()) {
            int inserted = sql.execute("""
                    INSERT INTO qa_snapshot (tenant_id, membership_id, thread_id, version_no, request_id, base_id, scope_code)
                    SELECT tenant_id, membership_id, ?, ?, ?, ?::uuid, scope_code FROM qa_actor
                    WHERE ?::uuid IS NULL OR EXISTS (SELECT FROM knowledge_base WHERE id = ?)
                    ON CONFLICT DO NOTHING
                    """, id, next, key, base, base, base);
            if (inserted == 1) return detail(id);
        }
        // A retry returns the live thread, never a cached authorization decision.
        if (sql.fetchOptional("""
                SELECT 1 FROM qa_snapshot WHERE thread_id = ? AND version_no = ?
                  AND request_id = ? AND base_id IS NOT DISTINCT FROM ?::uuid
                """, id, next, key, base).isEmpty()) throw conflict();
        return detail(id);
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT);
    }
}
