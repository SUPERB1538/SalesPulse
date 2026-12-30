package com.insurepulse.knowledge;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.insurepulse.identity.AccountService;
import jakarta.validation.constraints.NotNull;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class PublicationService {
    public enum Action { SUBMIT, APPROVE, REJECT, PUBLISH, WITHDRAW }
    public record Command(@NotNull Action action, OffsetDateTime validUntil) {}
    public record Publication(UUID documentId, int version, String filename, OffsetDateTime validFrom,
                              OffsetDateTime validUntil) {}
    public record Passage(String chunkId, Integer page, int firstParagraph, int lastParagraph,
                          int startOffset, int endOffset, String body) {}
    private record Target(UUID owner, boolean uploader, boolean reviewer, boolean latest, boolean ready,
                          String status, UUID approvedBy) {}

    private final DSLContext sql;
    private final AccountService accounts;

    PublicationService(DSLContext sql, AccountService accounts) {
        this.sql = sql;
        this.accounts = accounts;
    }

    private Target target(UUID base, UUID document, int version) {
        return sql.fetchOptional("""
                SELECT d.owner_id, a.can_upload,
                    EXISTS (SELECT FROM document_reviewer x WHERE x.tenant_id = d.tenant_id
                        AND x.document_id = d.id AND x.account_id = a.account_id),
                    NOT EXISTS (SELECT FROM document_version n WHERE n.tenant_id = d.tenant_id
                        AND n.document_id = d.id AND n.version_no > i.version_no),
                    i.search_state = 'READY' AND i.vector_state = 'VECTORIZED',
                    coalesce(r.status, 'DRAFT'), r.reviewed_by
                FROM document d JOIN knowledge_access a ON a.tenant_id = d.tenant_id AND a.base_id = d.base_id
                JOIN document_ingest i ON i.tenant_id = d.tenant_id AND i.document_id = d.id
                LEFT JOIN document_release r ON r.tenant_id = i.tenant_id AND r.document_id = i.document_id
                    AND r.version_no = i.version_no
                WHERE d.base_id = ? AND d.id = ? AND i.version_no = ?
                """, base, document, version).map(row -> row.into(Target.class))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public void change(String issuer, String subject, UUID base, UUID document, int version, String key, Command cmd) {
        var user = accounts.activate(issuer, subject);
        UUID tenant = user.tenantId(), actor = user.accountId();
        if (key == null || !key.matches("[a-zA-Z0-9._:-]{1,128}")
                || (cmd.validUntil() != null && cmd.action() != Action.PUBLISH)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", actor + ":" + key);
        sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))", document.toString());
        Target t = target(base, document, version);
        boolean review = cmd.action() == Action.APPROVE || cmd.action() == Action.REJECT;
        boolean owner = t.owner().equals(actor);
        if (review ? !t.reviewer() || owner : !owner || !t.uploader()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        var replay = sql.fetchOptional("""
                SELECT document_id = ? AND version_no = ? AND action = ? AND valid_until IS NOT DISTINCT FROM ?::timestamptz
                FROM release_event WHERE tenant_id = ? AND actor = ? AND request_key = ?
                """, document, version, cmd.action().name(), cmd.validUntil(), tenant, actor, key);
        if (replay.isPresent()) {
            require(replay.get().get(0, Boolean.class));
            return;
        }
        if (cmd.action() != Action.WITHDRAW) require(t.latest() && t.ready());
        switch (cmd.action()) {
            case SUBMIT -> {
                require(t.status().equals("DRAFT"));
                sql.execute("INSERT INTO document_release (tenant_id, document_id, version_no, status) "
                        + "VALUES (?, ?, ?, 'SUBMITTED')", tenant, document, version);
            }
            case APPROVE, REJECT -> {
                require(t.status().equals("SUBMITTED"));
                require(sql.execute("""
                        UPDATE document_release SET status = ?, reviewed_by = ?
                        WHERE tenant_id = ? AND document_id = ? AND version_no = ?
                        """, cmd.action() == Action.APPROVE ? "APPROVED" : "REJECTED",
                        actor, tenant, document, version) == 1);
            }
            case PUBLISH -> {
                require(t.status().equals("APPROVED") && !actor.equals(t.approvedBy()));
                // Recheck the independent reviewer's assignment, membership and ACL at publication time.
                AccountService.bind(sql, tenant, t.approvedBy());
                try {
                    require(target(base, document, version).reviewer());
                } finally {
                    AccountService.bind(sql, tenant, actor);
                }
                Integer old = sql.fetchOptional("""
                        UPDATE document_release SET status = 'REPLACED'
                        WHERE tenant_id = ? AND document_id = ? AND status = 'PUBLISHED' RETURNING version_no
                        """, tenant, document).map(r -> r.get(0, Integer.class)).orElse(null);
                require(sql.execute("""
                        UPDATE document_release SET status = 'PUBLISHED', published_by = ?, replaces = ?,
                            valid_from = statement_timestamp(), valid_until = ?::timestamptz
                        WHERE tenant_id = ? AND document_id = ? AND version_no = ?
                          AND (?::timestamptz IS NULL OR ?::timestamptz > statement_timestamp())
                        """, actor, old, cmd.validUntil(), tenant, document, version,
                        cmd.validUntil(), cmd.validUntil()) == 1);
            }
            case WITHDRAW -> {
                require(t.status().equals("PUBLISHED"));
                require(sql.execute("""
                        UPDATE document_release SET status = 'WITHDRAWN'
                        WHERE tenant_id = ? AND document_id = ? AND version_no = ?
                        """, tenant, document, version) == 1);
            }
        }
        sql.execute("""
                INSERT INTO release_event (tenant_id, document_id, version_no, actor, request_key, action, valid_until)
                VALUES (?, ?, ?, ?, ?, ?, ?::timestamptz)
                """, tenant, document, version, actor, key, cmd.action().name(), cmd.validUntil());
    }

    private static void require(boolean condition) {
        if (!condition) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }

    public List<Publication> published(String issuer, String subject, UUID base, UUID after) {
        accounts.activate(issuer, subject);
        if (sql.fetchOptional("SELECT 1 FROM knowledge_base WHERE id = ?", base).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return sql.fetch("""
                SELECT document_id, version_no, filename, valid_from, valid_until FROM published_version
                WHERE base_id = ? AND (?::uuid IS NULL OR document_id > ?) ORDER BY document_id LIMIT 50
                """, base, after, after).into(Publication.class);
    }

    public Passage resolve(String issuer, String subject, UUID base, UUID document, int version, int ordinal) {
        accounts.activate(issuer, subject);
        return sql.fetchOptional("""
                SELECT c.chunk_id, c.page, c.first_paragraph, c.last_paragraph, c.start_offset, c.end_offset, c.body
                FROM published_version p JOIN document_chunk c USING (tenant_id, document_id, version_no)
                WHERE p.base_id = ? AND p.document_id = ? AND p.version_no = ? AND c.ordinal = ?
                """, base, document, version, ordinal).map(row -> row.into(Passage.class))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public List<Passage> preview(String issuer, String subject, UUID base, UUID document, int version, int after) {
        var actor = accounts.activate(issuer, subject).accountId();
        Target t = target(base, document, version);
        if (!t.reviewer() || t.owner().equals(actor) || !t.latest() || !t.ready() || !t.status().equals("SUBMITTED")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return sql.fetch("""
                SELECT c.chunk_id, c.page, c.first_paragraph, c.last_paragraph, c.start_offset, c.end_offset, c.body
                FROM document_chunk c JOIN document_release r USING (tenant_id, document_id, version_no)
                JOIN document_reviewer a USING (tenant_id, document_id)
                WHERE c.document_id = ? AND c.version_no = ? AND c.ordinal > ?
                  AND a.account_id = ? AND r.status = 'SUBMITTED'
                ORDER BY c.ordinal LIMIT 50
                """, document, version, after, actor).into(Passage.class);
    }
}
