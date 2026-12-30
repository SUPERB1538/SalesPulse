package com.insurepulse.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import com.insurepulse.identity.AccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.jooq.DSLContext;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@SecurityRequirement(name = "bearerAuth")
class DownloadController {
    private record Original(String filename, String bucket, String key, long size, String sha256) {}
    private final TransactionTemplate tx;
    private final DSLContext sql;
    private final AccountService accounts;
    private final QuarantineStorage storage;

    DownloadController(TransactionTemplate tx, DSLContext sql, AccountService accounts, QuarantineStorage storage) {
        this.tx = tx;
        this.sql = sql;
        this.accounts = accounts;
        this.storage = storage;
    }

    @GetMapping(value = "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/download",
            produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @Operation(summary = "下载获准的当前发布版原件", operationId = "downloadDocument")
    @ApiResponse(responseCode = "200", description = "原件附件", content = @Content(
            mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE, schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "404", description = "原件不可用或不可见", content = @Content)
    @ApiResponse(responseCode = "503", description = "存储或完整性检查失败", content = @Content)
    ResponseEntity<byte[]> download(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId,
                                    @PathVariable UUID documentId, @PathVariable int version) {
        Original source = authorize(jwt, baseId, documentId, version, null, null);
        byte[] bytes;
        boolean intact;
        try {
            bytes = storage.read(source.bucket(), source.key(), source.size());
            intact = bytes.length == source.size() && source.sha256().equals(
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        } catch (Exception e) {
            authorize(jwt, baseId, documentId, version, source, "UNAVAILABLE");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        authorize(jwt, baseId, documentId, version, source, intact ? "AUTHORIZED" : "CORRUPT");
        if (!intact) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        String attachment = ContentDisposition.attachment().filename(source.filename(), StandardCharsets.UTF_8)
                .build().toString();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .cacheControl(CacheControl.noStore()).header(HttpHeaders.CONTENT_DISPOSITION, attachment)
                .header("X-Content-Type-Options", "nosniff").contentLength(bytes.length).body(bytes);
    }

    // Do not hold a connection during object I/O. Rebind the caller and check again
    // before releasing bytes. Commit the decision even if the HTTP response is a denial.
    private Original authorize(Jwt jwt, UUID base, UUID document, int version, Original expected, String outcome) {
        Original result = tx.execute(status -> {
            var user = accounts.activate(jwt.getClaimAsString("iss"), jwt.getSubject());
            Original file = sql.fetchOptional("""
                    SELECT filename, bucket, object_key, size_bytes, sha256 FROM downloadable_version
                    WHERE base_id = ? AND document_id = ? AND version_no = ?
                    """, base, document, version).map(row -> row.into(Original.class)).orElse(null);
            boolean allowed = file != null && (expected == null || expected.equals(file));
            if (!allowed || outcome != null) {
                sql.execute("""
                        INSERT INTO document_download_event (tenant_id, actor, requested_base, requested_document,
                            requested_version, outcome, sha256) VALUES (?, ?, ?, ?, ?, ?, ?)
                        """, user.tenantId(), user.accountId(), base, document, version, allowed ? outcome : "DENIED",
                        allowed && "AUTHORIZED".equals(outcome) ? file.sha256() : null);
            }
            return allowed ? file : null;
        });
        if (result == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return result;
    }
}
