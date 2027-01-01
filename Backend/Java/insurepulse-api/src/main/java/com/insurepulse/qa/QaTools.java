package com.insurepulse.qa;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.insurepulse.identity.AccountService;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Each tool request checks the current grant and reads its sources in one new database snapshot. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class QaTools {
    public record Ref(UUID id, int version) {}
    public record Scope(UUID tenantId, UUID baseId, String scopeCode, OffsetDateTime asOf,
                        List<Ref> documents, List<Ref> feedback, UUID nextDocument, UUID nextFeedback) {}
    public record Fact(UUID id, int revision, OffsetDateTime recordedAt, OffsetDateTime confirmedAt,
                       String productCode, String summary, String customerStage, String intentLevel,
                       String objectionCode, String nextAction, OffsetDateTime dueAt) {}
    public record Latest(OffsetDateTime asOf, List<Fact> feedback) {}
    public record Passage(UUID documentId, int version, String filename, OffsetDateTime validFrom,
                          OffsetDateTime validUntil, String chunkId, int ordinal, Integer page,
                          int firstParagraph, int lastParagraph, int startOffset, int endOffset, String body) {}

    private record Live(UUID membershipId, int version, UUID baseId, String scopeCode,
                        boolean changed, OffsetDateTime checkedAt) {}

    private static final int PAGE_SIZE = 50;
    private static final String FACTS = """
            SELECT f.id, r.revision_no, f.recorded_at, r.confirmed_at, f.product_code, r.summary,
                   r.customer_stage, r.intent_level, r.objection_code, r.next_action, r.due_at
            FROM feedback f JOIN feedback_revision r ON r.tenant_id=f.tenant_id AND r.feedback_id=f.id
            """;

    private final DSLContext sql;
    private final AccountService accounts;
    private final QaGrants grants;

    QaTools(DSLContext sql, AccountService accounts, QaGrants grants) {
        this.sql = sql;
        this.accounts = accounts;
        this.grants = grants;
    }

    // The Java question gateway can issue locally. Never forward the user's access token to the model.
    public QaGrants.Grant issue(Jwt user, UUID thread, int version) {
        var account = accounts.activate(user.getClaimAsString("iss"), user.getSubject());
        Live live = current(thread, version);
        Instant expiry = user.getExpiresAt();
        if (expiry == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        Instant deadline = Instant.now().plusSeconds(60);
        return grants.issue(new QaGrants.Context(account.tenantId(), account.accountId(), live.membershipId(),
                thread, version, live.baseId(), live.scopeCode(), expiry.isBefore(deadline) ? expiry : deadline));
    }

    private Live current(UUID thread, int version) {
        var live = sql.fetchOptional("""
                SELECT a.membership_id, q.version_no, q.base_id, q.scope_code, q.scope_changed, statement_timestamp()
                FROM qa_current_scope q CROSS JOIN qa_actor a WHERE q.id = ?
                """, thread).map(row -> row.into(Live.class)).orElseThrow(QaTools::hidden);
        if (live.version() != version || live.changed() || live.baseId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return live;
    }

    private Live authorize(QaGrants.Context ctx) {
        AccountService.bind(sql, ctx.tenantId(), ctx.accountId());
        Live live = current(ctx.threadId(), ctx.version());
        if (!live.membershipId().equals(ctx.membershipId()) || !live.baseId().equals(ctx.baseId())
                || !Objects.equals(live.scopeCode(), ctx.scopeCode())) throw hidden();
        return live;
    }

    public Scope scope(QaGrants.Context ctx, UUID afterDocument, UUID afterFeedback) {
        Live live = authorize(ctx);
        var documents = sql.fetch("""
                SELECT document_id, version_no FROM published_version
                WHERE base_id = ? AND (?::uuid IS NULL OR document_id > ?)
                ORDER BY document_id LIMIT ?
                """, live.baseId(), afterDocument, afterDocument, PAGE_SIZE + 1).into(Ref.class);
        var feedback = sql.fetch("""
                SELECT feedback_id, revision_no FROM feedback_index_ready
                WHERE ?::uuid IS NULL OR feedback_id > ?
                ORDER BY feedback_id LIMIT ?
                """, afterFeedback, afterFeedback, PAGE_SIZE + 1).into(Ref.class);
        return new Scope(ctx.tenantId(), live.baseId(), live.scopeCode(), live.checkedAt(),
                documents.stream().limit(PAGE_SIZE).toList(), feedback.stream().limit(PAGE_SIZE).toList(),
                next(documents), next(feedback));
    }

    public record Citation(int number, String kind, UUID id, int version, Integer ordinal,
                           String filename, Integer page, Integer firstParagraph, Integer lastParagraph,
                           OffsetDateTime validFrom, OffsetDateTime validUntil, OffsetDateTime confirmedAt,
                           String quote) {}

    // All proposed citations must still be readable in the same post-generation snapshot.
    public List<Citation> review(QaGrants.Context ctx, QaAnswer answer) {
        authorize(ctx);
        var latest = answer.intent() == QaAnswer.Intent.latest ? latest(ctx, 10).feedback() : List.<Fact>of();
        var checked = new java.util.ArrayList<Citation>();
        for (var ref : answer.refs()) {
            int number = checked.size() + 1;
            if (ref.kind() == QaAnswer.Kind.document) {
                var p = passage(ctx, ref.id(), ref.version(), ref.ordinal());
                if (!ref.matches(p.body())) throw hidden();
                checked.add(new Citation(number, "document", p.documentId(), p.version(), p.ordinal(),
                        p.filename(), p.page(), p.firstParagraph(), p.lastParagraph(),
                        p.validFrom(), p.validUntil(), null, ref.quote()));
            } else {
                var f = answer.intent() == QaAnswer.Intent.latest
                        ? latest.stream().filter(row -> row.id().equals(ref.id()) && row.revision() == ref.version())
                                .findFirst().orElseThrow(QaTools::hidden)
                        : feedback(ctx, ref.id(), ref.version());
                if (!ref.matches(f.summary())) throw hidden();
                checked.add(new Citation(number, "feedback", f.id(), f.revision(), null, null, null,
                        null, null, null, null, f.confirmedAt(), ref.quote()));
            }
        }
        return List.copyOf(checked);
    }

    private static UUID next(List<Ref> refs) {
        return refs.size() > PAGE_SIZE ? refs.get(PAGE_SIZE - 1).id() : null;
    }

    // Latest confirmation includes corrections and does not wait for either search engine.
    public Latest latest(QaGrants.Context ctx, int limit) {
        if (limit < 1 || limit > 50) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Live live = authorize(ctx);
        var feedback = sql.fetch(FACTS + """
                WHERE NOT EXISTS (SELECT FROM feedback_revision newer
                    WHERE newer.tenant_id=r.tenant_id AND newer.feedback_id=r.feedback_id
                      AND newer.revision_no > r.revision_no)
                ORDER BY r.confirmed_at DESC, f.id LIMIT ?
                """, limit).into(Fact.class);
        return new Latest(live.checkedAt(), feedback);
    }

    public Fact feedback(QaGrants.Context ctx, UUID id, int revision) {
        authorize(ctx);
        return sql.fetchOptional(FACTS + """
                JOIN feedback_index_ready i ON i.tenant_id=r.tenant_id AND i.feedback_id=r.feedback_id
                  AND i.revision_no=r.revision_no
                WHERE f.id=? AND r.revision_no=?
                """, id, revision).map(row -> row.into(Fact.class)).orElseThrow(QaTools::hidden);
    }

    public Passage passage(QaGrants.Context ctx, UUID id, int version, int ordinal) {
        Live live = authorize(ctx);
        return sql.fetchOptional("""
                SELECT p.document_id, p.version_no, p.filename, p.valid_from, p.valid_until, c.chunk_id,
                       c.ordinal, c.page, c.first_paragraph, c.last_paragraph, c.start_offset, c.end_offset, c.body
                FROM published_version p JOIN document_chunk c USING (tenant_id, document_id, version_no)
                WHERE p.base_id=? AND p.document_id=? AND p.version_no=? AND c.ordinal=?
                """, live.baseId(), id, version, ordinal).map(row -> row.into(Passage.class))
                .orElseThrow(QaTools::hidden);
    }

    private static ResponseStatusException hidden() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
