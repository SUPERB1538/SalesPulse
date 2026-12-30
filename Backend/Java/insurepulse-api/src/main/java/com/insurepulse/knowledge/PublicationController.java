package com.insurepulse.knowledge;

import java.util.List;
import java.util.UUID;

import com.insurepulse.knowledge.PublicationService.Command;
import com.insurepulse.knowledge.PublicationService.Passage;
import com.insurepulse.knowledge.PublicationService.Publication;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/knowledge-bases/{baseId}")
@SecurityRequirement(name = "bearerAuth")
public class PublicationController {
    private static final String VERSION = "/documents/{documentId}/versions/{version}";
    private final PublicationService service;

    PublicationController(PublicationService service) {
        this.service = service;
    }

    @PostMapping(VERSION + "/release")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "提交复核、通过、拒绝、发布或撤回指定版本", operationId = "changeRelease")
    public void change(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId, @PathVariable UUID documentId,
                       @PathVariable int version, @RequestHeader("Idempotency-Key") String key,
                       @RequestBody @Valid Command command) {
        service.change(jwt.getClaimAsString("iss"), jwt.getSubject(), baseId, documentId, version, key, command);
    }

    @GetMapping("/published")
    @Operation(summary = "列出可检索的当前生效版本，每页最多 50 条", operationId = "publishedVersions")
    public List<Publication> published(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId,
                                       @RequestParam(required = false) UUID after) {
        return service.published(jwt.getClaimAsString("iss"), jwt.getSubject(), baseId, after);
    }

    @GetMapping(VERSION + "/chunks/{ordinal}")
    @Operation(summary = "重新验证权限和发布状态并读取引用", operationId = "resolvePassage")
    public Passage resolve(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId,
                           @PathVariable UUID documentId, @PathVariable int version, @PathVariable int ordinal) {
        return service.resolve(jwt.getClaimAsString("iss"), jwt.getSubject(), baseId, documentId, version, ordinal);
    }

    @GetMapping(VERSION + "/review")
    @Operation(summary = "指定复核人预览待审版本，每页最多 50 块", operationId = "reviewPassages")
    public List<Passage> preview(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID baseId,
                                 @PathVariable UUID documentId, @PathVariable int version,
                                 @RequestParam(defaultValue = "0") int after) {
        return service.preview(jwt.getClaimAsString("iss"), jwt.getSubject(), baseId, documentId, version, after);
    }
}
