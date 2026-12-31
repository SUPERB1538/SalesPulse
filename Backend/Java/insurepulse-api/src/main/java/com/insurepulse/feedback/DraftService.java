package com.insurepulse.feedback;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.insurepulse.identity.AccountService;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jooq.DSLContext;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class DraftService {
    public enum Product { CI, MEDICAL, LIFE, ACCIDENT }

    @Schema(requiredProperties = {"rawMessage"})
    public record DraftInput(UUID draftId, Integer baseVersion, String customerRef, Product productCode,
                             @Schema(maxLength = 4000) String rawMessage, @Schema(maxLength = 500) String nextAction) {
        @JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            throw new IllegalArgumentException("Unsupported draft field");
        }

        void validate() {
            if ((draftId == null) != (baseVersion == null)
                    || baseVersion != null && (baseVersion < 1 || baseVersion == Integer.MAX_VALUE)
                    || customerRef != null && !customerRef.matches("CUST-[A-Z0-9]{4,8}")
                    || !validText(rawMessage, 4000) || nextAction != null && !validText(nextAction, 500)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }

        private static boolean validText(String text, int limit) {
            return text != null && !text.isBlank() && text.indexOf(0) < 0
                    && text.codePointCount(0, text.length()) <= limit;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(requiredProperties = {"draftId", "version", "rawMessage", "savedAt"})
    public record FeedbackDraft(UUID draftId, int version, String customerRef, Product productCode,
                                String rawMessage, String nextAction, OffsetDateTime savedAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(requiredProperties = {"draftId", "version", "preview", "savedAt"})
    public record DraftSummary(UUID draftId, int version, String customerRef, String preview, OffsetDateTime savedAt) {}

    @Schema(requiredProperties = {"customerRefs", "recent"})
    public record DraftWorkspace(List<String> customerRefs, List<DraftSummary> recent) {}

    private record Writer(UUID tenant, UUID membership) {}
    private static final String FIELDS =
            "draft_id, version_no, customer_ref, product_code, raw_message, next_action, saved_at";
    private final AccountService accounts;
    private final DSLContext sql;
    private final StringRedisTemplate redis;

    DraftService(AccountService accounts, DSLContext sql, StringRedisTemplate redis) {
        this.accounts = accounts;
        this.sql = sql;
        this.redis = redis;
    }

    private Writer activate(String issuer, String subject) {
        accounts.activate(issuer, subject);
        return sql.fetchOptional("SELECT tenant_id, membership_id FROM feedback_writer")
                .map(row -> row.into(Writer.class))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    public DraftWorkspace list(String issuer, String subject) {
        activate(issuer, subject);
        var refs = sql.fetch("SELECT customer_ref FROM feedback_customer ORDER BY customer_ref")
                .getValues(0, String.class);
        var rows = sql.fetch("""
                SELECT * FROM (
                    SELECT DISTINCT ON (draft_id) draft_id, version_no, customer_ref,
                           left(raw_message, 60) AS preview, saved_at
                    FROM open_feedback_draft ORDER BY draft_id, version_no DESC
                ) recent ORDER BY saved_at DESC, draft_id LIMIT 20
                """).into(DraftSummary.class);
        return new DraftWorkspace(refs, rows);
    }

    public FeedbackDraft detail(String issuer, String subject, UUID id) {
        activate(issuer, subject);
        return sql.fetchOptional("SELECT " + FIELDS + " FROM open_feedback_draft WHERE draft_id = ?"
                        + " ORDER BY version_no DESC LIMIT 1", id)
                .map(row -> row.into(FeedbackDraft.class))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public FeedbackDraft save(String issuer, String subject, UUID key, DraftInput input) {
        Writer writer = activate(issuer, subject);
        input.validate();
        if (input.customerRef() != null && sql.fetchOptional(
                "SELECT 1 FROM feedback_customer WHERE customer_ref = ?", input.customerRef()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (seenRecently(writer, key)) {
            var previous = replay(key, input);
            if (previous != null) return previous;
        }
        if (input.draftId() != null) {
            lockDraft(sql, input.draftId());
            if (sql.fetchOptional("SELECT 1 FROM feedback f JOIN feedback_writer w USING (tenant_id, membership_id) WHERE f.id = ?",
                    input.draftId()).isPresent()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        if (input.draftId() != null && sql.fetchOptional(
                "SELECT 1 FROM feedback_draft WHERE draft_id = ? AND version_no = ?",
                input.draftId(), input.baseVersion()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        // Competing edits target the same next version. The unique request key also
        // catches concurrent creates and retries after Redis expiry or rollback.
        var inserted = sql.fetchOptional("""
                INSERT INTO feedback_draft (tenant_id, membership_id, draft_id, version_no, request_id,
                    customer_ref, product_code, raw_message, next_action)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING RETURNING
                """ + FIELDS, writer.tenant(), writer.membership(),
                input.draftId() == null ? UUID.randomUUID() : input.draftId(),
                input.baseVersion() == null ? 1 : input.baseVersion() + 1, key, input.customerRef(),
                input.productCode() == null ? null : input.productCode().name(), input.rawMessage(), input.nextAction());
        if (inserted.isPresent()) return inserted.get().into(FeedbackDraft.class);
        var previous = replay(key, input);
        if (previous == null) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return previous;
    }

    static void lockDraft(DSLContext sql, UUID id) {
        sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 2))", id.toString());
    }

    @Transactional
    public SuggestionClient.FeedbackSuggestion trace(String issuer, String subject, FeedbackDraft draft,
                                                      SuggestionClient.FeedbackSuggestion result) {
        lockDraft(sql, draft.draftId());
        var latest = detail(issuer, subject, draft.draftId());
        if (latest.version() != draft.version()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        UUID source = sql.fetchSingle("""
                INSERT INTO feedback_suggestion_source (tenant_id, membership_id, draft_id, draft_version,
                                                        rule_version, model_version)
                SELECT tenant_id, membership_id, ?, ?, ?, ? FROM feedback_writer RETURNING id
                """, draft.draftId(), draft.version(), result.ruleVersion(), result.modelVersion()).get(0, UUID.class);
        return result.withSource(source);
    }

    // Only a short-lived retry hint. Never cache text or an authorization decision.
    private boolean seenRecently(Writer writer, UUID key) {
        String marker = "insurepulse:draft:" + writer.tenant() + ":" + writer.membership() + ":" + key;
        try {
            return Boolean.FALSE.equals(redis.opsForValue().setIfAbsent(marker, "1", Duration.ofMinutes(10)));
        } catch (DataAccessException unavailable) {
            return false;
        }
    }

    private FeedbackDraft replay(UUID key, DraftInput input) {
        return sql.fetchOptional("SELECT " + FIELDS + " FROM feedback_draft WHERE request_id = ?", key)
                .map(row -> {
                    var saved = row.into(FeedbackDraft.class);
                    boolean sameTarget = input.draftId() == null ? saved.version() == 1
                            : input.draftId().equals(saved.draftId()) && input.baseVersion() + 1 == saved.version();
                    if (!sameTarget || !Objects.equals(input.customerRef(), saved.customerRef())
                            || input.productCode() != saved.productCode() || !input.rawMessage().equals(saved.rawMessage())
                            || !Objects.equals(input.nextAction(), saved.nextAction())) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT);
                    }
                    return saved;
                }).orElse(null);
    }
}
