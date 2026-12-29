package com.insurepulse.knowledge;

import java.util.UUID;

import com.insurepulse.identity.AccountService;
import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class IngestQueue {
    record Task(UUID tenant, UUID document, int version, UUID uploader, UUID lease, int attempts) {}
    record Source(UUID lease, UUID document, int version, String bucket, String key, String type,
                  long size, String sha256) {}

    private final DSLContext sql;

    IngestQueue(DSLContext sql) {
        this.sql = sql;
    }

    private void dispatch() {
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'on', true)");
    }

    // Keep locks short. Object transfer and antivirus I/O run outside this transaction.
    Source reserve() {
        dispatch();
        var candidate = sql.fetchOptional("""
                WITH ready AS (
                    SELECT tenant_id, document_id, version_no FROM document_ingest
                    WHERE (state = 'PENDING_SCAN' AND available_at <= statement_timestamp())
                       OR (state IN ('SCANNING', 'PARSING') AND lease_until <= statement_timestamp())
                    ORDER BY available_at, created_at, document_id, version_no DESC
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE document_ingest i SET state = 'SCANNING', lease_id = gen_random_uuid(),
                    lease_until = statement_timestamp() + interval '2 minutes', scanned_at = NULL,
                    attempts = attempts + 1
                FROM ready r WHERE (i.tenant_id, i.document_id, i.version_no) =
                    (r.tenant_id, r.document_id, r.version_no)
                RETURNING i.tenant_id, i.document_id, i.version_no, i.uploaded_by, i.lease_id, i.attempts
                """).map(row -> row.into(Task.class));
        if (candidate.isEmpty()) return null;
        var task = candidate.get();
        if (task.attempts() > 5) {
            close(task.lease(), "FAILED", null);
            return null;
        }
        return current(task);
    }

    private Source current(Task task) {
        AccountService.bind(sql, task.tenant(), task.uploader());
        // Serialize the version check with appendDocumentVersion.
        sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))", task.document().toString());
        var latest = sql.fetchOptional("""
                SELECT ?::uuid AS lease, v.document_id, v.version_no, v.bucket, v.object_key, v.media_type,
                       v.size_bytes, v.sha256
                FROM document_version v JOIN document d ON d.tenant_id = v.tenant_id AND d.id = v.document_id
                JOIN knowledge_access a ON a.tenant_id = d.tenant_id AND a.base_id = d.base_id
                WHERE v.tenant_id = ? AND v.document_id = ? AND a.account_id = d.owner_id AND a.can_upload
                ORDER BY v.version_no DESC LIMIT 1
                """, task.lease(), task.tenant(), task.document()).map(row -> row.into(Source.class));
        if (latest.isEmpty() || latest.get().version() != task.version()) {
            close(task.lease(), latest.isEmpty() ? "ACCESS_REVOKED" : "SUPERSEDED", null);
            return null;
        }
        return latest.get();
    }

    private boolean valid(UUID lease, String state) {
        dispatch();
        return sql.fetchOptional("""
                SELECT tenant_id, document_id, version_no, uploaded_by, lease_id, attempts FROM document_ingest
                WHERE lease_id = ? AND state = ? AND lease_until > statement_timestamp() FOR UPDATE
                """, lease, state).map(row -> current(row.into(Task.class)) != null).orElse(false);
    }

    boolean scanned(UUID lease) {
        if (!valid(lease, "SCANNING")) return false;
        return sql.execute("""
                UPDATE document_ingest SET state = 'PARSING', scanned_at = statement_timestamp(),
                    lease_until = statement_timestamp() + interval '2 minutes'
                WHERE lease_id = ? AND lease_until > statement_timestamp()
                """, lease) == 1;
    }

    void scanFailed(UUID lease, boolean rejected) {
        dispatch();
        if (rejected) {
            close(lease, "REJECTED", null);
        } else {
            sql.execute("""
                    UPDATE document_ingest SET state = 'PENDING_SCAN', lease_id = NULL, lease_until = NULL,
                        available_at = statement_timestamp() + interval '30 seconds', attempts = attempts - 1
                    WHERE lease_id = ? AND state = 'SCANNING'
                    """, lease);
        }
    }

    boolean finish(UUID lease, String state, String json) {
        return valid(lease, "PARSING") && close(lease, state, json);
    }

    private boolean close(UUID lease, String state, String json) {
        return sql.execute("""
                UPDATE document_ingest SET state = ?, lease_id = NULL, lease_until = NULL,
                    parts = ?::jsonb, parsed_at = CASE WHEN ? = 'PARSED' THEN statement_timestamp() END
                WHERE lease_id = ? AND lease_until > statement_timestamp()
                """, state, json, state, lease) == 1;
    }
}
