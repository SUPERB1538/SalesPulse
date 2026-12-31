package com.insurepulse.feedback;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.insurepulse.feedback.DraftService.FeedbackDraft;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

@Component
public class SuggestionClient {
    public enum Stage { LEAD, NEEDS_CONFIRMED, SOLUTION, PROPOSAL, APPLICATION, WON, LOST, ON_HOLD }
    public enum Intent { A, B, C, D }
    public enum Objection { PRICE, COVERAGE, EXCLUSION, TRUST, UNDERWRITING, SERVICE, COMPETITOR, OTHER }
    public enum Provider { rules, model }
    public enum SuggestionField {
        customerStage, intentLevel, objectionCode, summary, suggestedNextAction, nextActionDueAt
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(requiredProperties = {"summary", "provider", "ruleVersion", "uncertainFields"})
    public record FeedbackSuggestion(Stage customerStage, Intent intentLevel, Objection objectionCode,
            String summary, String suggestedNextAction, String dueText, OffsetDateTime nextActionDueAt,
            Provider provider, String modelVersion, String ruleVersion, Set<SuggestionField> uncertainFields,
            java.util.UUID suggestionId) {
        FeedbackSuggestion withSource(java.util.UUID id) {
            return new FeedbackSuggestion(customerStage, intentLevel, objectionCode, summary, suggestedNextAction,
                    dueText, nextActionDueAt, provider, modelVersion, ruleVersion, uncertainFields, id);
        }
        boolean valid() {
            return suggestionId == null && provider != null && required(summary, 2000) && required(ruleVersion, 64)
                    && (provider == Provider.model ? required(modelVersion, 128) : modelVersion == null)
                    && (suggestedNextAction == null || required(suggestedNextAction, 500))
                    && (dueText == null || required(dueText, 128))
                    && (nextActionDueAt == null || suggestedNextAction != null && dueText != null)
                    && uncertainFields != null && uncertainFields.stream().noneMatch(java.util.Objects::isNull);
        }

        private static boolean required(String text, int max) {
            return text != null && !text.isBlank() && text.indexOf(0) < 0
                    && text.codePointCount(0, text.length()) <= max;
        }
    }

    private record Note(String rawMessage, String nextAction, OffsetDateTime savedAt) {}
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final URI uri;
    private final ObjectMapper mapper;
    private final String key;

    public SuggestionClient(@Value("${AI_PORT:8000}") int port,
                            @Value("${FEEDBACK_AI_PASSWORD:}") String key, ObjectMapper mapper) {
        this.uri = URI.create("http://127.0.0.1:" + port + "/internal/v1/feedback/suggestions");
        this.mapper = mapper;
        this.key = key;
    }

    public FeedbackSuggestion generate(FeedbackDraft draft) {
        if (key.length() < 32) throw unavailable();
        var note = new Note(draft.rawMessage(), draft.nextAction(), draft.savedAt());
        try {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(18))
                    .header("X-Feedback-Key", key).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(note))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 422) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
            if (response.statusCode() != 200 || response.body().length > 65536) throw unavailable();
            FeedbackSuggestion result = mapper.readerFor(FeedbackSuggestion.class)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(response.body());
            if (result == null || !result.valid()) throw unavailable();
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | JacksonException | IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
