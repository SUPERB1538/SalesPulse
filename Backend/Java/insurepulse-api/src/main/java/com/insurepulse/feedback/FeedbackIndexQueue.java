package com.insurepulse.feedback;

import java.util.UUID;

import com.insurepulse.identity.AccountService;
import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.insurepulse.config.EmbeddingModel.BGE_M3;

@Service
@Transactional
public class FeedbackIndexQueue {
    public record Job(UUID lease, UUID tenant, UUID feedback, int revision, boolean purge, String model,
                      String summary, String nextAction, String product, String stage, String intent, String objection) {}

    private record Lease(UUID token, UUID tenant, UUID feedback, int revision, UUID actor, int attempts, boolean purge) {
        String key() {
            return tenant + ":" + feedback + ":" + revision;
        }
    }

    private final DSLContext sql;

    public FeedbackIndexQueue(DSLContext sql) {
        this.sql = sql;
    }

    private void dispatch() {
        // This short single-row poll expands multiple RLS predicates. Compiling them on
        // every claim costs more than executing the query. Never change the pooled session.
        sql.execute("SET LOCAL jit = off");
        sql.fetchOne("SELECT set_config('insurepulse.feedback_dispatch', 'on', true)");
    }

    public Job claim() {
        dispatch();
        var lease = sql.fetchOptional("""
                WITH candidate AS (
                    SELECT o.event_id, (o.state IN ('CLEANUP','PURGING','READY') OR o.attempts >= 5
                        OR EXISTS (SELECT FROM feedback_outbox n WHERE n.tenant_id=o.tenant_id
                            AND n.feedback_id=o.feedback_id AND n.revision_no>o.revision_no)) AS purge
                    FROM feedback_outbox o
                    WHERE o.state NOT IN ('PURGED','FAILED') AND o.available_at <= statement_timestamp()
                      AND (o.lease_until IS NULL OR o.lease_until <= statement_timestamp())
                      AND (o.state <> 'READY' OR EXISTS (
                          SELECT FROM feedback_outbox n WHERE n.tenant_id=o.tenant_id
                            AND n.feedback_id=o.feedback_id AND n.revision_no>o.revision_no))
                    ORDER BY o.available_at, o.created_at, o.revision_no
                    LIMIT 1 FOR UPDATE OF o SKIP LOCKED
                )
                UPDATE feedback_outbox o SET state=CASE WHEN c.purge THEN 'PURGING' ELSE 'INDEXING' END,
                    lease_id=gen_random_uuid(), lease_until=statement_timestamp()+interval '5 minutes',
                    attempts=attempts+CASE WHEN c.purge THEN 0 ELSE 1 END, indexed_at=NULL, model=NULL
                FROM candidate c WHERE o.event_id=c.event_id
                RETURNING o.lease_id, o.tenant_id, o.feedback_id, o.revision_no, o.actor, o.attempts, c.purge
                """).map(row -> row.into(Lease.class)).orElse(null);
        if (lease == null) return null;
        if (!lease.purge()) {
            var job = current(lease);
            if (job != null) return job;
            sql.execute("UPDATE feedback_outbox SET state='PURGING' WHERE lease_id=?", lease.token());
        }
        return new Job(lease.token(), lease.tenant(), lease.feedback(), lease.revision(), true, BGE_M3,
                null, null, null, null, null, null);
    }

    private Job current(Lease lease) {
        AccountService.bind(sql, lease.tenant(), lease.actor());
        DraftService.lockDraft(sql, lease.feedback());
        return sql.fetchOptional("""
                SELECT r.summary, r.next_action, f.product_code, r.customer_stage, r.intent_level, r.objection_code
                FROM feedback_revision r JOIN feedback f ON f.tenant_id=r.tenant_id AND f.id=r.feedback_id
                JOIN current_reader c ON c.tenant_id=r.tenant_id AND c.membership_id=r.membership_id
                WHERE r.tenant_id=? AND r.feedback_id=? AND r.revision_no=?
                  AND NOT EXISTS (SELECT FROM feedback_revision n WHERE n.tenant_id=r.tenant_id
                        AND n.feedback_id=r.feedback_id AND n.revision_no>r.revision_no)
                """, lease.tenant(), lease.feedback(), lease.revision())
                .map(r -> new Job(lease.token(), lease.tenant(), lease.feedback(), lease.revision(), false, BGE_M3,
                        r.get(0, String.class), r.get(1, String.class), r.get(2, String.class),
                        r.get(3, String.class), r.get(4, String.class), r.get(5, String.class))).orElse(null);
    }

    public boolean finish(UUID token, String key, String model, boolean purge) {
        return complete(token, key, model, purge, false);
    }

    public boolean retry(UUID token) {
        return complete(token, null, null, false, true);
    }

    private boolean complete(UUID token, String key, String model, boolean purge, boolean retry) {
        dispatch();
        var lease = sql.fetchOptional("""
                SELECT lease_id, tenant_id, feedback_id, revision_no, actor, attempts, state='PURGING'
                FROM feedback_outbox WHERE lease_id=? AND lease_until > statement_timestamp() FOR UPDATE
                """, token).map(r -> r.into(Lease.class)).orElse(null);
        if (lease == null || !retry && (purge != lease.purge() || !BGE_M3.equals(model)
                || !lease.key().equals(key))) return false;

        boolean stale = !lease.purge() && current(lease) == null;
        String next;
        if (lease.purge()) {
            next = retry ? "CLEANUP" : lease.attempts() >= 5 ? "FAILED" : "PURGED";
        } else if (stale || (retry && lease.attempts() >= 5)) {
            next = "CLEANUP";
        } else {
            next = retry ? "PENDING" : "READY";
        }
        int delay = retry ? 10 * (1 << Math.min(4, Math.max(0, lease.attempts() - 1))) : 0;
        boolean ready = next.equals("READY");
        int updated = sql.execute("""
                UPDATE feedback_outbox SET state=?, lease_id=NULL, lease_until=NULL,
                    available_at=statement_timestamp()+? * interval '1 second',
                    indexed_at=CASE WHEN ? THEN statement_timestamp() END, model=?
                WHERE lease_id=? AND lease_until > statement_timestamp()
                """, next, delay, ready, ready ? BGE_M3 : null, token);
        return updated == 1 && !stale;
    }
}
