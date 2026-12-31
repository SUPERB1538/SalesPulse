package com.insurepulse.feedback;

import java.util.UUID;

import com.insurepulse.feedback.DraftService.FeedbackDraft;
import com.insurepulse.feedback.SuggestionClient.FeedbackSuggestion;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@SecurityRequirement(name = "bearerAuth")
public class SuggestionController {
    private final DraftService drafts;
    private final SuggestionClient client;

    public SuggestionController(DraftService drafts, SuggestionClient client) {
        this.drafts = drafts;
        this.client = client;
    }

    @PostMapping("/api/v1/feedback/drafts/{id}/versions/{version}/suggestions")
    @Operation(summary = "为本人当前草稿生成待确认建议，只记录来源，不发布", operationId = "suggestFeedback")
    public FeedbackSuggestion suggest(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                      @PathVariable int version) {
        FeedbackDraft source = current(jwt, id, version);
        // Keep the model call outside database transactions. Recheck live access and version on return.
        FeedbackSuggestion result = client.generate(source);
        return drafts.trace(jwt.getClaimAsString("iss"), jwt.getSubject(), source, result);
    }

    private FeedbackDraft current(Jwt jwt, UUID id, int version) {
        var draft = drafts.detail(jwt.getClaimAsString("iss"), jwt.getSubject(), id);
        if (draft.version() != version) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return draft;
    }
}
