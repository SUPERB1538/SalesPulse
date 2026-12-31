package com.insurepulse.feedback;

import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.insurepulse.feedback.SuggestionClient.Intent;
import com.insurepulse.feedback.SuggestionClient.Objection;
import com.insurepulse.feedback.SuggestionClient.Stage;
import com.insurepulse.identity.AccountService;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class FeedbackService {
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?:\\d[\\s-]*){11}|[\\w.+-]+@[\\w.-]+\\.\\w+|身份证|银行卡号|病历号");

    @Schema(requiredProperties = {"confirmed", "summary"})
    public record Confirmation(Boolean confirmed, @Schema(maxLength = 2000) String summary,
                               Stage customerStage, Intent intentLevel, Objection objectionCode,
                               @Schema(maxLength = 500) String suggestedNextAction,
                               OffsetDateTime nextActionDueAt, UUID suggestionId) {
        @JsonAnySetter
        public void rejectUnknown(String field, Object value) {
            throw new IllegalArgumentException("Unsupported confirmation field");
        }

        void validate() {
            if (!Boolean.TRUE.equals(confirmed) || !valid(summary, 2000)
                    || suggestedNextAction != null && !valid(suggestedNextAction, 500)
                    || nextActionDueAt != null && (suggestedNextAction == null || nextActionDueAt.getNano() != 0
                    || nextActionDueAt.getYear() < 1 || nextActionDueAt.getYear() > 9999)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            checkSensitive(summary);
            if (suggestedNextAction != null) checkSensitive(suggestedNextAction);
        }

        private static boolean valid(String text, int max) {
            return text != null && !text.isBlank() && text.indexOf(0) < 0
                    && text.codePointCount(0, text.length()) <= max;
        }
    }

    public enum IndexState { PENDING, INDEXING, RETRYING, READY, FAILED, SUPERSEDED }

    @Schema(requiredProperties = {"id", "revision"})
    public record FeedbackRef(UUID id, int revision) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(requiredProperties = {"id", "revision", "owner", "rawMessage", "summary", "confirmedAt", "canRevise", "indexState"})
    public record PublishedFeedback(UUID id, int revision, String owner, String customerRef,
            DraftService.Product productCode, String rawMessage, String summary, Stage customerStage,
            Intent intentLevel, Objection objectionCode, String suggestedNextAction, OffsetDateTime nextActionDueAt,
            OffsetDateTime confirmedAt, boolean canRevise, IndexState indexState, OffsetDateTime indexedAt) {}

    private static final String PROJECTION = """
            SELECT f.id, r.revision_no, a.display_name, f.customer_ref, f.product_code, f.raw_message,
                   r.summary, r.customer_stage, r.intent_level, r.objection_code, r.next_action, r.due_at,
                   r.confirmed_at, EXISTS (SELECT FROM feedback_writer w WHERE w.tenant_id=f.tenant_id
                                            AND w.membership_id=f.membership_id) AS can_revise,
                   %s
            FROM feedback f JOIN feedback_revision r ON r.tenant_id=f.tenant_id AND r.feedback_id=f.id
            JOIN team_membership m ON m.tenant_id=f.tenant_id AND m.id=f.membership_id
            JOIN account a ON a.tenant_id=m.tenant_id AND a.id=m.account_id
            """;
    // Idempotent writes return the original receipt. Only read endpoints project live progress.
    private static final String RECEIPT = PROJECTION.formatted("'PENDING' AS index_state, NULL::timestamptz AS indexed_at");
    private static final String SELECT = PROJECTION.formatted("""
                   CASE WHEN EXISTS (SELECT FROM feedback_revision n WHERE n.tenant_id=r.tenant_id
                             AND n.feedback_id=r.feedback_id AND n.revision_no>r.revision_no) THEN 'SUPERSEDED'
                        WHEN o.state='READY' THEN 'READY'
                        WHEN o.state='PENDING' AND o.attempts>0 THEN 'RETRYING'
                        WHEN o.state='PENDING' THEN 'PENDING'
                        WHEN o.state='INDEXING' OR o.state IS NULL THEN 'INDEXING'
                        ELSE 'FAILED' END AS index_state,
                   o.indexed_at
            """) + """
            LEFT JOIN feedback_outbox o ON o.tenant_id=r.tenant_id AND o.feedback_id=r.feedback_id
                AND o.revision_no=r.revision_no
            """;

    private final DSLContext sql;
    private final AccountService accounts;

    public FeedbackService(DSLContext sql, AccountService accounts) {
        this.sql = sql;
        this.accounts = accounts;
    }

    public List<PublishedFeedback> recent(String issuer, String subject) {
        accounts.activate(issuer, subject);
        return sql.fetch(SELECT + """
                WHERE r.revision_no=(SELECT max(x.revision_no) FROM feedback_revision x
                    WHERE x.tenant_id=f.tenant_id AND x.feedback_id=f.id)
                ORDER BY r.confirmed_at DESC, f.id LIMIT 50
                """).into(PublishedFeedback.class);
    }

    public List<FeedbackRef> indexed(String issuer, String subject, UUID after) {
        accounts.activate(issuer, subject);
        return sql.fetch("""
                SELECT feedback_id, revision_no FROM feedback_index_ready
                WHERE (?::uuid IS NULL OR feedback_id > ?::uuid)
                ORDER BY feedback_id LIMIT 50
                """, after, after).into(FeedbackRef.class);
    }

    // An index hit is only a locator. Recheck ACL and the current version in the same read as the text.
    public PublishedFeedback evidence(String issuer, String subject, UUID id, int revision) {
        accounts.activate(issuer, subject);
        return sql.fetchOptional(SELECT + """
                JOIN feedback_index_ready i ON i.tenant_id=r.tenant_id AND i.feedback_id=r.feedback_id
                    AND i.revision_no=r.revision_no
                WHERE f.id=? AND r.revision_no=?
                """, id, revision).map(row -> row.into(PublishedFeedback.class)).orElseThrow(FeedbackService::hidden);
    }

    public List<PublishedFeedback> history(String issuer, String subject, UUID id) {
        accounts.activate(issuer, subject);
        var rows = sql.fetch(SELECT + " WHERE f.id = ? ORDER BY r.revision_no DESC", id).into(PublishedFeedback.class);
        if (rows.isEmpty()) throw hidden();
        return rows;
    }

    @Transactional
    public PublishedFeedback confirm(String issuer, String subject, UUID id, int version, boolean publish,
                                     UUID key, Confirmation input) {
        var actor = accounts.activate(issuer, subject);
        input.validate();
        if (version < 1 || version == Integer.MAX_VALUE || (!publish && input.suggestionId() != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        UUID tenant = actor.tenantId();
        UUID member = sql.fetchOptional("SELECT membership_id FROM feedback_writer")
                .map(row -> row.get(0, UUID.class))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));

        // Serialize equal requests, then edits/publication for this draft across all API instances.
        sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 3))", member + ":" + key);
        DraftService.lockDraft(sql, id);
        int revision = publish ? 1 : version + 1;
        var previous = sql.fetchOptional("""
                SELECT feedback_id, revision_no, draft_version, summary, customer_stage, intent_level,
                       objection_code, next_action, due_at, suggestion_id FROM feedback_revision
                WHERE tenant_id=? AND membership_id=? AND request_id=?
                """, tenant, member, key);
        if (previous.isPresent()) {
            var row = previous.get();
            OffsetDateTime due = row.get("due_at", OffsetDateTime.class);
            if (!id.equals(row.get("feedback_id")) || revision != row.get("revision_no", Integer.class)
                    || publish && version != row.get("draft_version", Integer.class)
                    || !input.summary().equals(row.get("summary"))
                    || !Objects.equals(code(input.customerStage()), row.get("customer_stage"))
                    || !Objects.equals(code(input.intentLevel()), row.get("intent_level"))
                    || !Objects.equals(code(input.objectionCode()), row.get("objection_code"))
                    || !Objects.equals(input.suggestedNextAction(), row.get("next_action"))
                    || publish && !Objects.equals(input.suggestionId(), row.get("suggestion_id"))
                    || !Objects.equals(due == null ? null : due.toInstant(),
                            input.nextActionDueAt() == null ? null : input.nextActionDueAt().toInstant())) throw conflict();
            return read(id, revision);
        }
        UUID source = input.suggestionId();
        int draftVersion;
        if (publish) {
            draftVersion = version;
            publishDraft(tenant, member, id, version, source);
        } else {
            var latest = sql.fetchOptional("""
                    SELECT revision_no, draft_version, suggestion_id FROM feedback_revision
                    WHERE feedback_id=? AND membership_id=? ORDER BY revision_no DESC LIMIT 1
                    """, id, member).orElseThrow(FeedbackService::hidden);
            if (latest.get(0, Integer.class) != version) throw conflict();
            draftVersion = latest.get(1, Integer.class);
            source = latest.get(2, UUID.class);
        }
        sql.execute("""
                INSERT INTO feedback_revision (tenant_id, feedback_id, revision_no, membership_id, draft_version,
                    request_id, suggestion_id, summary, customer_stage, intent_level, objection_code, next_action, due_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::timestamptz)
                """, tenant, id, revision, member, draftVersion, key, source, input.summary(), code(input.customerStage()),
                code(input.intentLevel()), code(input.objectionCode()), input.suggestedNextAction(), input.nextActionDueAt());
        return read(id, revision);
    }

    private void publishDraft(UUID tenant, UUID member, UUID id, int version, UUID source) {
        var draft = sql.fetchOptional("""
                SELECT version_no, raw_message FROM feedback_draft WHERE draft_id=?
                ORDER BY version_no DESC LIMIT 1
                """, id).orElseThrow(FeedbackService::hidden);
        if (draft.get(0, Integer.class) != version || sql.fetchOptional(
                "SELECT 1 FROM feedback WHERE id=?", id).isPresent()) throw conflict();
        checkSensitive(draft.get(1, String.class));
        if (source != null && sql.fetchOptional("""
                SELECT 1 FROM feedback_suggestion_source WHERE draft_id=? AND draft_version=? AND id=?
                """, id, version, source).isEmpty()) throw conflict();

        int created = sql.execute("""
                INSERT INTO feedback (tenant_id, id, membership_id, draft_version, customer_ref, product_code, raw_message)
                SELECT tenant_id, draft_id, membership_id, version_no, customer_ref, product_code, raw_message
                FROM feedback_draft WHERE draft_id=? AND version_no=?
                """, id, version);
        if (created != 1) throw hidden();
        sql.execute("""
                INSERT INTO feedback_acl (tenant_id, feedback_id, membership_id, reader_id, relation)
                VALUES (?, ?, ?, ?, 'OWNER')
                """, tenant, id, member, member);
        sql.execute("""
                INSERT INTO feedback_acl (tenant_id, feedback_id, membership_id, reader_id, relation)
                SELECT tenant_id, ?, id, manager_membership_id, 'MANAGER' FROM team_membership
                WHERE tenant_id=? AND id=? AND manager_membership_id IS NOT NULL
                """, id, tenant, member);
    }

    private PublishedFeedback read(UUID id, int revision) {
        return sql.fetchOptional(RECEIPT + " WHERE f.id=? AND r.revision_no=?", id, revision)
                .map(r -> r.into(PublishedFeedback.class)).orElseThrow(FeedbackService::hidden);
    }

    private static void checkSensitive(String text) {
        if (SENSITIVE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    private static String code(Enum<?> value) { return value == null ? null : value.name(); }
    private static ResponseStatusException hidden() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
    private static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT); }
}
