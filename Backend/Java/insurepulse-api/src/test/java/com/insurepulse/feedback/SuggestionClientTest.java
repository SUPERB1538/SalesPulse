package com.insurepulse.feedback;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SuggestionClientTest {
    @Test
    void exchangesOnlyNoteFieldsAndRejectsInvalidResponses() throws Exception {
        var mapper = new ObjectMapper();
        var fixture = mapper.readTree(Files.readString(Path.of("../../contracts/feedback-suggestion.json")));
        var note = fixture.get("note");
        var draft = new DraftService.FeedbackDraft(UUID.randomUUID(), 1, "CUST-1234", DraftService.Product.CI,
                note.get("rawMessage").asString(), note.get("nextAction").asString(),
                OffsetDateTime.parse(note.get("savedAt").asString()));
        String key = UUID.randomUUID().toString();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var client = new SuggestionClient(server.getAddress().getPort(), key, mapper);
        var count = new AtomicInteger();
        server.createContext("/internal/v1/feedback/suggestions", exchange -> {
            int i = count.getAndIncrement();
            int status = switch (i) { case 1 -> 422; case 2 -> 503; default -> 200; };
            var payload = mapper.readTree(exchange.getRequestBody().readAllBytes());
            if (!"POST".equals(exchange.getRequestMethod()) || !note.equals(payload)
                    || !key.equals(exchange.getRequestHeaders().getFirst("X-Feedback-Key"))
                    || exchange.getRequestHeaders().containsKey("Authorization")) status = 403;
            String valid = fixture.get("suggestion").toString();
            byte[] body = switch (i) {
                case 0 -> valid.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                case 3 -> valid.replace("PRICE", "INVALID").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                case 4 -> ("{\"publish\":true," + valid.substring(1)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                default -> "private upstream error".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            };
            exchange.sendResponseHeaders(status, body.length);
            try (var stream = exchange.getResponseBody()) { stream.write(body); }
        });
        server.start();
        try {
            var result = client.generate(draft);
            assertThat(result.intentLevel()).isEqualTo(SuggestionClient.Intent.A);
            assertThat(result.nextActionDueAt().toInstant()).isEqualTo("2027-01-27T06:30:00Z");
            for (int code : new int[]{422, 503, 503, 503, 503}) {
                assertThatThrownBy(() -> client.generate(draft)).isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(code))
                        .hasMessageNotContaining("private upstream error");
            }
        } finally {
            server.stop(0);
        }
        assertThatThrownBy(() -> client.generate(draft)).isInstanceOf(ResponseStatusException.class);
    }
}
