package com.insurepulse.knowledge;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.insurepulse.identity.AccountService;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class KnowledgeService {
    @Schema(requiredProperties = {"id", "name", "departmentId", "classification", "canUpload"})
    public record Library(UUID id, String name, UUID departmentId, String classification, boolean canUpload) {}

    @Schema(requiredProperties = {"documentId", "version", "filename", "mediaType", "sizeBytes", "sha256",
            "uploadedAt", "state", "vectorState", "searchState", "releaseState", "canManage", "canReview", "canDownload"})
    public record Version(UUID documentId, int version, String filename, String mediaType, long sizeBytes,
                          String sha256, OffsetDateTime uploadedAt, String state, String vectorState,
                          String searchState, String releaseState, boolean canManage, boolean canReview,
                          boolean canDownload, Integer publishedVersion) {}

    private static final String LIBRARIES = """
            SELECT k.id, k.name, k.department_id, k.classification, x.can_upload
            FROM knowledge_base k JOIN knowledge_access x ON x.tenant_id = k.tenant_id AND x.base_id = k.id
            """;
    private static final String VERSIONS = """
            SELECT v.document_id, v.version_no, v.filename, v.media_type, v.size_bytes, v.sha256,
                   v.uploaded_at, i.state, i.vector_state, i.search_state,
                   CASE WHEN r.status = 'PUBLISHED' AND r.valid_until <= statement_timestamp() THEN 'EXPIRED'
                        ELSE coalesce(r.status, 'DRAFT') END AS release_state,
                   a.can_upload AND d.owner_id = a.account_id AS can_manage,
                   a.account_id <> d.owner_id AND EXISTS (
                       SELECT FROM document_reviewer x WHERE x.tenant_id = d.tenant_id
                         AND x.document_id = d.id AND x.account_id = a.account_id) AS can_review,
                   EXISTS (SELECT FROM downloadable_version x WHERE x.tenant_id = v.tenant_id
                       AND x.document_id = v.document_id AND x.version_no = v.version_no) AS can_download,
                   (SELECT p.version_no FROM published_version p
                       WHERE p.tenant_id = v.tenant_id AND p.document_id = v.document_id) AS published_version
            FROM document_version v JOIN document_ingest i USING (tenant_id, document_id, version_no)
            LEFT JOIN document_release r USING (tenant_id, document_id, version_no)
            JOIN document d ON d.tenant_id = v.tenant_id AND d.id = v.document_id
            JOIN knowledge_access a ON a.tenant_id = d.tenant_id AND a.base_id = d.base_id
            """;

    private final DSLContext sql;
    private final AccountService accounts;
    private final QuarantineStorage storage;

    KnowledgeService(DSLContext sql, AccountService accounts, QuarantineStorage storage) {
        this.sql = sql;
        this.accounts = accounts;
        this.storage = storage;
    }

    public List<Library> libraries(String issuer, String subject) {
        accounts.activate(issuer, subject);
        return sql.fetch(LIBRARIES).into(Library.class);
    }

    private Library library(UUID base) {
        return sql.fetchOptional(LIBRARIES + " WHERE k.id = ?", base)
                .map(row -> row.into(Library.class)).orElseThrow(KnowledgeService::hidden);
    }

    private UUID owner(UUID base, UUID document) {
        return sql.fetchOptional("SELECT owner_id FROM document WHERE base_id = ? AND id = ?", base, document)
                .map(row -> row.get(0, UUID.class)).orElseThrow(KnowledgeService::hidden);
    }

    public List<Version> documents(String issuer, String subject, UUID base, UUID after) {
        accounts.activate(issuer, subject);
        library(base);
        return sql.fetch(VERSIONS + """
                WHERE d.base_id = ? AND (?::uuid IS NULL OR d.id > ?)
                  AND v.version_no = (SELECT max(prev.version_no) FROM document_version prev
                      WHERE prev.tenant_id = d.tenant_id AND prev.document_id = d.id)
                ORDER BY d.id LIMIT 50
                """, base, after, after).into(Version.class);
    }

    public List<Version> versions(String issuer, String subject, UUID base, UUID document, Integer before) {
        accounts.activate(issuer, subject);
        owner(base, document);
        return sql.fetch(VERSIONS + """
                WHERE d.base_id = ? AND d.id = ? AND (?::integer IS NULL OR v.version_no < ?)
                ORDER BY v.version_no DESC LIMIT 50
                """, base, document, before, before).into(Version.class);
    }

    @Transactional
    public Version upload(String issuer, String subject, UUID base, UUID target, String key, MultipartFile file) {
        var account = accounts.activate(issuer, subject);
        UUID actor = account.accountId();
        UUID tenant = account.tenantId();
        if (!library(base).canUpload() || (target != null && !owner(base, target).equals(actor))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (key == null || !key.matches("[a-zA-Z0-9._:-]{1,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        Upload content = Upload.read(file);
        // Serialize retries separately from concurrent revisions, including the first request.
        sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", actor + ":" + key);
        var prior = sql.fetchOptional(VERSIONS + " WHERE v.uploaded_by = ? AND v.request_key = ? AND d.base_id = ?",
                actor, key, base).map(row -> row.into(Version.class));
        if (prior.isPresent()) {
            Version v = prior.get();
            boolean sameTarget = target == null ? v.version() == 1 : v.version() > 1 && target.equals(v.documentId());
            if (sameTarget && v.sha256().equals(content.sha256()) && v.filename().equals(content.filename())) return v;
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }

        UUID document = target != null ? target : UUID.randomUUID();
        int number = 1;
        if (target == null) {
            sql.execute("INSERT INTO document (tenant_id, id, base_id, owner_id) VALUES (?, ?, ?, ?)",
                    tenant, document, base, actor);
        } else {
            sql.fetchOne("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))", document.toString());
            number = sql.fetchOptional("""
                    SELECT max(version_no) + 1 FROM document_version WHERE tenant_id = ? AND document_id = ?
                    HAVING count(*) > 0
                    """, tenant, document).map(row -> row.get(0, Integer.class)).orElseThrow(KnowledgeService::hidden);
        }
        var location = storage.put(tenant, document, content);
        try {
            sql.execute("""
                    INSERT INTO document_version (tenant_id, document_id, version_no, uploaded_by, request_key,
                        filename, media_type, size_bytes, sha256, bucket, object_key)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, tenant, document, number, actor, key, content.filename(), content.mediaType(),
                    content.bytes().length, content.sha256(), location.bucket(), location.key());
            sql.execute("INSERT INTO document_ingest (tenant_id, document_id, version_no, uploaded_by) VALUES (?, ?, ?, ?)",
                    tenant, document, number, actor);
        } catch (DataAccessException e) {
            if ("23505".equals(e.sqlState())) throw new ResponseStatusException(HttpStatus.CONFLICT);
            if ("42501".equals(e.sqlState())) throw hidden();
            throw e;
        }
        return sql.fetchOptional(VERSIONS + " WHERE d.id = ? AND v.version_no = ?", document, number)
                .map(row -> row.into(Version.class)).orElseThrow(KnowledgeService::hidden);
    }

    private static ResponseStatusException hidden() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
