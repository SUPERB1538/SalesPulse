package com.insurepulse.knowledge;

import java.util.List;
import java.util.UUID;

import com.insurepulse.knowledge.KnowledgeService.Library;
import com.insurepulse.knowledge.KnowledgeService.Version;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping(value = "/api/v1/knowledge-bases", produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "401", description = "令牌缺失或无效", content = @Content)
@ApiResponse(responseCode = "403", description = "账户或操作未授权", content = @Content)
@ApiResponse(responseCode = "404", description = "资源不存在或不可见", content = @Content)
public class KnowledgeController {
    private final KnowledgeService knowledge;

    KnowledgeController(KnowledgeService knowledge) {
        this.knowledge = knowledge;
    }

    @GetMapping
    @Operation(summary = "列出当前账户可访问的部门知识库", operationId = "knowledgeBases")
    @ApiResponse(responseCode = "200", description = "可见条目", useReturnTypeSchema = true)
    public List<Library> libraries(@AuthenticationPrincipal Jwt jwt) {
        return knowledge.libraries(jwt.getClaimAsString("iss"), jwt.getSubject());
    }

    @GetMapping("/{baseId}/documents")
    @Operation(summary = "列出可见文档的最新上传版本，每页最多 50 条", operationId = "knowledgeDocuments")
    @ApiResponse(responseCode = "200", description = "可见条目", useReturnTypeSchema = true)
    public List<Version> documents(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId,
                                   @RequestParam(required = false) UUID after) {
        return knowledge.documents(jwt.getClaimAsString("iss"), jwt.getSubject(), baseId, after);
    }

    @GetMapping("/{baseId}/documents/{documentId}/versions")
    @Operation(summary = "倒序列出文档版本，每页最多 50 条", operationId = "documentVersions")
    @ApiResponse(responseCode = "200", description = "可见条目", useReturnTypeSchema = true)
    public List<Version> versions(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId,
                                  @PathVariable UUID documentId, @RequestParam(required = false) Integer before) {
        return knowledge.versions(jwt.getClaimAsString("iss"), jwt.getSubject(), baseId, documentId, before);
    }

    @PostMapping(value = "/{baseId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ApiResponse(responseCode = "400", description = "文件名、文件或幂等键无效", content = @Content)
    @ApiResponse(responseCode = "409", description = "幂等键冲突", content = @Content)
    @ApiResponse(responseCode = "413", description = "文件过大", content = @Content)
    @ApiResponse(responseCode = "415", description = "文件类型不支持", content = @Content)
    @ApiResponse(responseCode = "503", description = "隔离存储不可用", content = @Content)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "上传至隔离区并登记首版", operationId = "createDocument")
    @ApiResponse(responseCode = "201", description = "已登记", useReturnTypeSchema = true)
    public Version create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId,
                          @RequestHeader("Idempotency-Key") String key, @RequestPart("file") MultipartFile file) {
        return knowledge.upload(jwt.getClaimAsString("iss"), jwt.getSubject(), baseId, null, key, file);
    }

    @PostMapping(value = "/{baseId}/documents/{documentId}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ApiResponse(responseCode = "400", description = "文件名、文件或幂等键无效", content = @Content)
    @ApiResponse(responseCode = "409", description = "幂等键冲突", content = @Content)
    @ApiResponse(responseCode = "413", description = "文件过大", content = @Content)
    @ApiResponse(responseCode = "415", description = "文件类型不支持", content = @Content)
    @ApiResponse(responseCode = "503", description = "隔离存储不可用", content = @Content)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "为已有文档追加不可变版本", operationId = "appendDocumentVersion")
    @ApiResponse(responseCode = "201", description = "已登记", useReturnTypeSchema = true)
    public Version append(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId, @PathVariable UUID documentId,
                          @RequestHeader("Idempotency-Key") String key, @RequestPart("file") MultipartFile file) {
        return knowledge.upload(jwt.getClaimAsString("iss"), jwt.getSubject(), baseId, documentId, key, file);
    }
}
