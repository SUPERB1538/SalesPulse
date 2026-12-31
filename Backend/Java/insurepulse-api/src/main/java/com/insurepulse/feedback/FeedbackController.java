package com.insurepulse.feedback;

import java.util.List;
import java.util.UUID;

import com.insurepulse.feedback.FeedbackService.Confirmation;
import com.insurepulse.feedback.FeedbackService.PublishedFeedback;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@SecurityRequirement(name = "bearerAuth")
@RequestMapping("/api/v1/feedback")
class FeedbackController {
    private final FeedbackService service;

    FeedbackController(FeedbackService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "读取最近 50 条可见的正式反馈", operationId = "recentFeedback")
    List<PublishedFeedback> list(@AuthenticationPrincipal Jwt jwt) {
        return service.recent(jwt.getClaimAsString("iss"), jwt.getSubject());
    }

    @GetMapping("/indexed")
    @Operation(summary = "分页读取当前可检索的反馈标识和版本，每页最多 50 条", operationId = "indexedFeedback")
    List<FeedbackService.FeedbackRef> indexed(@AuthenticationPrincipal Jwt jwt,
                                              @RequestParam(required = false) UUID after) {
        return service.indexed(jwt.getClaimAsString("iss"), jwt.getSubject(), after);
    }

    @GetMapping("/{id}/revisions/{revision}/evidence")
    @Operation(summary = "核验检索命中的当前版本及阅读权限", operationId = "feedbackEvidence")
    PublishedFeedback evidence(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @PathVariable int revision) {
        return service.evidence(jwt.getClaimAsString("iss"), jwt.getSubject(), id, revision);
    }

    @GetMapping("/{id}/revisions")
    @Operation(summary = "按版本倒序读取反馈修订历史", operationId = "feedbackHistory")
    List<PublishedFeedback> history(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return service.history(jwt.getClaimAsString("iss"), jwt.getSubject(), id);
    }

    @PostMapping("/drafts/{id}/versions/{version}/publish")
    @Operation(summary = "本人确认并发布当前草稿", operationId = "publishFeedback")
    PublishedFeedback publish(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @PathVariable int version,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody Confirmation input) {
        return service.confirm(jwt.getClaimAsString("iss"), jwt.getSubject(), id, version, true, key, input);
    }

    @PostMapping("/{id}/revisions/{version}/revise")
    @Operation(summary = "本人根据最新版本追加更正", operationId = "reviseFeedback")
    PublishedFeedback revise(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @PathVariable int version,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody Confirmation input) {
        return service.confirm(jwt.getClaimAsString("iss"), jwt.getSubject(), id, version, false, key, input);
    }
}
