package com.insurepulse.knowledge;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.insurepulse.identity.AccountService;
import com.insurepulse.knowledge.IngestController.Part;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
class VectorQueue {
    static final String MODEL = "BAAI/bge-m3@5617a9f61b028005a4858fdac845db406aefb181";
    record Lease(UUID tenant, UUID document, int version, UUID owner, UUID token, int attempts) {}
    record Job(UUID lease, UUID tenant, UUID base, UUID department, UUID owner, UUID document,
               int version, String classification, String model, Part[] parts) {}
    // Paragraphs are one-based. Offsets count Unicode code points, end exclusive.
    record Span(int first, int last, int start, int end) {}

    private final DSLContext sql;
    private final ObjectMapper mapper;

    VectorQueue(DSLContext sql, ObjectMapper mapper) {
        this.sql = sql;
        this.mapper = mapper;
    }

    private void dispatch() {
        sql.fetchOne("SELECT set_config('insurepulse.dispatch', 'on', true)");
    }

    Job claim() {
        dispatch();
        var lease = sql.fetchOptional("""
                WITH candidate AS (
                    SELECT tenant_id, document_id, version_no FROM document_ingest
                    WHERE state = 'PARSED' AND (
                        (vector_state = 'PENDING' AND vector_after <= statement_timestamp())
                        OR (vector_state = 'EMBEDDING' AND vector_until <= statement_timestamp()))
                    ORDER BY vector_after, parsed_at, document_id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE document_ingest i SET vector_state = 'EMBEDDING', vector_lease = gen_random_uuid(),
                    vector_until = statement_timestamp() + interval '15 minutes', vector_attempts = vector_attempts + 1
                FROM candidate c WHERE (i.tenant_id, i.document_id, i.version_no) =
                    (c.tenant_id, c.document_id, c.version_no)
                RETURNING i.tenant_id, i.document_id, i.version_no, i.uploaded_by, i.vector_lease, i.vector_attempts
                """).map(row -> row.into(Lease.class)).orElse(null);
        if (lease == null) return null;
        if (lease.attempts() > 5) {
            release(lease, "FAILED");
            return null;
        }
        return current(lease);
    }

    private Job current(Lease lease) {
        AccountService.bind(sql, lease.tenant(), lease.owner());
        sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))", lease.document().toString());
        var job = sql.fetchOptional("""
                SELECT d.base_id, k.department_id, k.classification, i.parts::text AS parts
                FROM document_ingest i
                JOIN document d ON d.tenant_id = i.tenant_id AND d.id = i.document_id
                JOIN knowledge_base k ON k.tenant_id = d.tenant_id AND k.id = d.base_id
                JOIN knowledge_access a ON a.tenant_id = k.tenant_id AND a.base_id = k.id
                WHERE i.vector_lease = ? AND i.vector_until > statement_timestamp()
                  AND a.can_upload AND a.account_id = d.owner_id
                  AND NOT EXISTS (SELECT FROM document_version n WHERE n.tenant_id = i.tenant_id
                      AND n.document_id = i.document_id AND n.version_no > i.version_no)
                """, lease.token()).map(row -> new Job(lease.token(), lease.tenant(),
                        row.get("base_id", UUID.class), row.get("department_id", UUID.class), lease.owner(),
                        lease.document(), lease.version(), row.get("classification", String.class), MODEL,
                        mapper.readValue(row.get("parts", String.class), Part[].class))).orElse(null);
        if (job == null) release(lease, "SKIPPED");
        return job;
    }

    private void release(Lease lease, String state) {
        sql.execute("""
                UPDATE document_ingest SET vector_state = ?, vector_lease = NULL, vector_until = NULL,
                    vector_after = statement_timestamp() + interval '30 seconds' WHERE vector_lease = ?
                """, state, lease.token());
    }

    boolean finish(UUID token, String model, List<Span> spans) {
        dispatch();
        var lease = sql.fetchOptional("""
                SELECT tenant_id, document_id, version_no, uploaded_by, vector_lease, vector_attempts
                FROM document_ingest WHERE vector_lease = ? AND vector_state = 'EMBEDDING'
                  AND vector_until > statement_timestamp() FOR UPDATE
                """, token).map(row -> row.into(Lease.class)).orElse(null);
        if (lease == null) return false;
        Job job = current(lease);
        if (job == null) return false;
        if (spans == null) {
            release(lease, lease.attempts() >= 5 ? "FAILED" : "PENDING");
            return true;
        }
        if (!MODEL.equals(model)) throw invalid();
        sql.fetchOne("SELECT set_config('insurepulse.vector_lease', ?, true)", token.toString());
        store(job, spans);
        int updated = sql.execute("""
                UPDATE document_ingest SET vector_state = 'VECTORIZED', vector_lease = NULL, vector_until = NULL,
                    vector_model = ?, vector_count = ?, vectorized_at = statement_timestamp()
                WHERE vector_lease = ? AND vector_until > statement_timestamp()
                """, MODEL, spans.size(), token);
        if (updated != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return true;
    }

    // Reconstruct text from the scanned source. The worker can submit only an ordered,
    // gap-free partition of the original, never new text, ACLs or source identifiers.
    private void store(Job job, List<Span> spans) {
        Part[] parts = job.parts();
        var insert = sql.batch("""
                INSERT INTO document_chunk (tenant_id, document_id, version_no, ordinal, page,
                    first_paragraph, last_paragraph, start_offset, end_offset, body)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """);
        int next = 1, offset = 0, ordinal = 0;
        for (Span span : spans) {
            if (span == null || span.first() != next || span.start() != offset
                    || span.last() < next || span.last() > parts.length) throw invalid();
            Integer page = parts[next - 1].page();
            StringBuilder body = new StringBuilder();
            for (int p = next; p <= span.last(); p++) {
                Part part = parts[p - 1];
                if (!Objects.equals(part.page(), page) || part.paragraph() != p) throw invalid();
                String text = part.text();
                int length = text.codePointCount(0, text.length());
                int start = p == next ? offset : 0;
                int end = p == span.last() ? span.end() : length;
                if (end <= start || end > length) throw invalid();
                if (p > next) body.append('\n');
                body.append(text, text.offsetByCodePoints(0, start), text.offsetByCodePoints(0, end));
                if (body.codePointCount(0, body.length()) > 512) throw invalid();
                offset = end == length ? 0 : end;
            }
            next = span.last() + (offset == 0 ? 1 : 0);
            insert.bind(job.tenant(), job.document(), job.version(), ++ordinal, page,
                    span.first(), span.last(), span.start(), span.end(), body.toString());
        }
        if (next != parts.length + 1 || offset != 0) throw invalid();
        insert.execute();
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
}
