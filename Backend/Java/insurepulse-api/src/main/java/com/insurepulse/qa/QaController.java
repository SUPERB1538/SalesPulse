package com.insurepulse.qa;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
class QaController {
    private final QaService service;

    QaController(QaService service) {
        this.service = service;
    }

    @GetMapping("/me/scope")
    @Operation(summary = "当前反馈范围及获准绑定的部门知识库", operationId = "qaScope")
    QaService.QaScope scope(@AuthenticationPrincipal Jwt jwt) {
        return service.scope(jwt.getClaimAsString("iss"), jwt.getSubject());
    }

    @GetMapping("/qa/threads")
    @Operation(summary = "本人最近 20 个会话，下一页传入上页末尾 ID", operationId = "listQaThreads")
    List<QaService.QaSummary> list(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) UUID before) {
        return service.list(jwt.getClaimAsString("iss"), jwt.getSubject(), before);
    }

    @GetMapping("/qa/threads/{id}")
    @Operation(summary = "重新核验会话绑定与当前授权", operationId = "getQaThread")
    QaService.QaThread get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return service.get(jwt.getClaimAsString("iss"), jwt.getSubject(), id);
    }

    @PostMapping("/qa/threads")
    @Operation(summary = "创建私人会话，继承仍有效的上次绑定", operationId = "createQaThread")
    QaService.QaThread create(@AuthenticationPrincipal Jwt jwt, @RequestHeader("Idempotency-Key") UUID key,
                              @RequestBody QaService.NewThread input) {
        return service.create(jwt.getClaimAsString("iss"), jwt.getSubject(), key, input);
    }

    @PutMapping("/qa/threads/{id}/bindings")
    @Operation(summary = "更换会话绑定，传空列表清空范围", operationId = "bindQaThread")
    QaService.QaThread bind(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                            @RequestHeader("Idempotency-Key") UUID key, @RequestBody QaService.Bindings input) {
        return service.bind(jwt.getClaimAsString("iss"), jwt.getSubject(), id, key, input);
    }
}
