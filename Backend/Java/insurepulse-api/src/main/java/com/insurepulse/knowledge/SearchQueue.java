package com.insurepulse.knowledge;

import java.util.List;
import java.util.UUID;

import com.insurepulse.identity.AccountService;
import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class SearchQueue {
    record Lease(UUID token, UUID tenant, UUID document, int version, UUID owner, int attempts, boolean purge) {}
    record Chunk(String id, int ordinal, int page, int first, int last, int start, int end, String body) {}
    record Job(UUID lease, UUID tenant, UUID document, int version, boolean purge, UUID owner, UUID base,
               UUID department, String classification, String model, List<Chunk> chunks) {}

    private final DSLContext sql;

    SearchQueue(DSLContext sql) {
        this.sql = sql;
    }

    private void dispatch() {
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'on', true)");
    }

    Job claim() {
        dispatch();
        // A later upload retires only drafts. Cleanup has no dependency on the former owner's access.
        var lease = sql.fetchOptional("""
                WITH work AS (
                    SELECT i.tenant_id, i.document_id, i.version_no, i.search_state, i.search_after,
                        i.vectorized_at, (i.vector_state <> 'VECTORIZED' OR i.search_state IN ('FAILED','PURGING')
                        OR (i.search_state <> 'READY' AND i.search_attempts >= 5)
                        OR coalesce(r.status IN ('REPLACED','REJECTED','WITHDRAWN'), false)
                        OR coalesce(r.valid_until <= statement_timestamp(), false)
                        OR (r.status IS DISTINCT FROM 'PUBLISHED' AND EXISTS (
                            SELECT FROM document_ingest n WHERE n.tenant_id = i.tenant_id
                                AND n.document_id = i.document_id AND n.version_no > i.version_no))) AS purge
                    FROM document_ingest i LEFT JOIN document_release r USING (tenant_id, document_id, version_no)
                    WHERE i.vector_state IN ('VECTORIZED','SKIPPED','FAILED') AND i.search_state <> 'PURGED'
                      AND i.search_after <= statement_timestamp()
                      AND (i.search_until IS NULL OR i.search_until <= statement_timestamp())
                ), candidate AS (
                    SELECT w.* FROM work w JOIN document_ingest x USING (tenant_id, document_id, version_no)
                    WHERE w.purge OR w.search_state IN ('PENDING','INDEXING')
                    ORDER BY w.search_after, w.purge DESC, w.vectorized_at, w.document_id
                    LIMIT 1 FOR UPDATE OF x SKIP LOCKED
                )
                UPDATE document_ingest i SET search_state = CASE WHEN c.purge THEN 'PURGING' ELSE 'INDEXING' END,
                    search_lease = gen_random_uuid(), search_until = statement_timestamp() + interval '5 minutes',
                    search_attempts = search_attempts + 1
                FROM candidate c WHERE (i.tenant_id, i.document_id, i.version_no) =
                    (c.tenant_id, c.document_id, c.version_no)
                RETURNING i.search_lease, i.tenant_id, i.document_id, i.version_no, i.uploaded_by,
                    i.search_attempts, c.purge
                """).map(row -> row.into(Lease.class)).orElse(null);
        if (lease == null) return null;
        if (lease.purge()) {
            return new Job(lease.token(), lease.tenant(), lease.document(), lease.version(), true,
                    null, null, null, null, null, List.of());
        }
        return current(lease);
    }

    private Job current(Lease lease) {
        AccountService.bind(sql, lease.tenant(), lease.owner());
        sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))", lease.document().toString());
        var source = sql.fetchOptional("""
                SELECT d.base_id, k.department_id, k.classification, i.vector_model, i.vector_count
                FROM document_ingest i JOIN document d ON d.tenant_id = i.tenant_id AND d.id = i.document_id
                JOIN knowledge_base k ON k.tenant_id = d.tenant_id AND k.id = d.base_id
                JOIN knowledge_access a ON a.tenant_id = k.tenant_id AND a.base_id = k.id
                WHERE i.search_lease = ? AND i.search_until > statement_timestamp()
                  AND a.can_upload AND a.account_id = d.owner_id
                  AND NOT EXISTS (SELECT FROM document_version n WHERE n.tenant_id = i.tenant_id
                      AND n.document_id = i.document_id AND n.version_no > i.version_no)
                """, lease.token());
        if (source.isPresent()) {
            var row = source.get();
            List<Chunk> chunks = sql.fetch("""
                    SELECT chunk_id, ordinal, coalesce(page, 0), first_paragraph, last_paragraph,
                        start_offset, end_offset, body FROM document_chunk
                    WHERE tenant_id = ? AND document_id = ? AND version_no = ? ORDER BY ordinal
                    """, lease.tenant(), lease.document(), lease.version()).into(Chunk.class);
            if (chunks.size() == row.get("vector_count", Integer.class)) {
                return new Job(lease.token(), lease.tenant(), lease.document(), lease.version(), false, lease.owner(),
                        row.get("base_id", UUID.class), row.get("department_id", UUID.class),
                        row.get("classification", String.class), row.get("vector_model", String.class), chunks);
            }
        }
        complete(lease, "FAILED");
        return null;
    }

    boolean finish(UUID token, List<String> ids) {
        dispatch();
        var lease = sql.fetchOptional("""
                SELECT search_lease, tenant_id, document_id, version_no, uploaded_by, search_attempts,
                    search_state = 'PURGING' FROM document_ingest
                WHERE search_lease = ? AND search_until > statement_timestamp() FOR UPDATE
                """, token).map(row -> row.into(Lease.class)).orElse(null);
        if (lease == null) return false;
        if (ids == null) {
            return complete(lease, lease.purge() || lease.attempts() >= 5 ? "FAILED" : "PENDING");
        }
        if (lease.purge()) return ids.isEmpty() && complete(lease, "PURGED");
        Job job = current(lease);
        if (job == null) return false;
        if (!ids.equals(job.chunks().stream().map(Chunk::id).toList())) {
            complete(lease, "PENDING");
            return false;
        }
        return complete(lease, "READY");
    }

    private boolean complete(Lease lease, String state) {
        return sql.execute("""
                UPDATE document_ingest SET search_state = ?, search_lease = NULL, search_until = NULL,
                    indexed_at = CASE WHEN ? = 'READY' THEN statement_timestamp() ELSE indexed_at END,
                    search_after = statement_timestamp() + CASE WHEN ? IN ('FAILED','PENDING')
                        THEN interval '30 seconds' ELSE interval '0 seconds' END
                WHERE search_lease = ? AND search_until > statement_timestamp()
                """, state, state, state, lease.token()) == 1;
    }
}
