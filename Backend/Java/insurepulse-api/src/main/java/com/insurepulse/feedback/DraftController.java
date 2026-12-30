package com.insurepulse.feedback;

import java.util.UUID;

import com.insurepulse.feedback.DraftService.DraftInput;
import com.insurepulse.feedback.DraftService.DraftWorkspace;
import com.insurepulse.feedback.DraftService.FeedbackDraft;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/feedback/drafts")
@SecurityRequirement(name = "bearerAuth")
class DraftController {
    private final DraftService service;

    DraftController(DraftService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "本人可选客户引用及最近 20 份草稿", operationId = "listFeedbackDrafts")
    DraftWorkspace list(@AuthenticationPrincipal Jwt jwt) {
        return service.list(jwt.getClaimAsString("iss"), jwt.getSubject());
    }

    @GetMapping("/{id}")
    @Operation(summary = "读取本人最新草稿", operationId = "getFeedbackDraft")
    FeedbackDraft detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return service.detail(jwt.getClaimAsString("iss"), jwt.getSubject(), id);
    }

    @PostMapping
    @Operation(summary = "保存私人草稿，编辑时传入草稿 ID 和原版本号", operationId = "saveFeedbackDraft")
    FeedbackDraft save(@AuthenticationPrincipal Jwt jwt, @RequestHeader("Idempotency-Key") UUID key,
                       @RequestBody DraftInput input) {
        return service.save(jwt.getClaimAsString("iss"), jwt.getSubject(), key, input);
    }
}
