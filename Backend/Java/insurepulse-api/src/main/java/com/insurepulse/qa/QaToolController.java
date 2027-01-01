package com.insurepulse.qa;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequestMapping("/internal/v1/qa/threads/{thread}/versions/{version}")
class QaToolController {
    private final QaTools tools;
    private final QaGrants grants;

    QaToolController(QaTools tools, QaGrants grants) {
        this.tools = tools;
        this.grants = grants;
    }

    @PostMapping("/grant")
    QaGrants.Grant issue(@AuthenticationPrincipal Jwt user, @PathVariable UUID thread, @PathVariable int version) {
        return tools.issue(user, thread, version);
    }

    @GetMapping("/scope")
    QaTools.Scope scope(@RequestHeader(value = "X-QA-Grant", required = false) String token,
                        @PathVariable UUID thread, @PathVariable int version,
                        @RequestParam(required = false) UUID afterDocument,
                        @RequestParam(required = false) UUID afterFeedback) {
        return tools.scope(grants.read(token, thread, version), afterDocument, afterFeedback);
    }

    @GetMapping("/latest")
    QaTools.Latest latest(@RequestHeader(value = "X-QA-Grant", required = false) String token,
                          @PathVariable UUID thread, @PathVariable int version,
                          @RequestParam(defaultValue = "10") int limit) {
        return tools.latest(grants.read(token, thread, version), limit);
    }

    @GetMapping("/feedback/{id}/revisions/{revision}")
    QaTools.Fact feedback(@RequestHeader(value = "X-QA-Grant", required = false) String token,
                          @PathVariable UUID thread, @PathVariable int version,
                          @PathVariable UUID id, @PathVariable int revision) {
        return tools.feedback(grants.read(token, thread, version), id, revision);
    }

    @GetMapping("/documents/{id}/versions/{documentVersion}/chunks/{ordinal}")
    QaTools.Passage passage(@RequestHeader(value = "X-QA-Grant", required = false) String token,
                            @PathVariable UUID thread, @PathVariable int version, @PathVariable UUID id,
                            @PathVariable int documentVersion, @PathVariable int ordinal) {
        return tools.passage(grants.read(token, thread, version), id, documentVersion, ordinal);
    }
}
