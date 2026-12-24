package com.insurepulse.system;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import com.insurepulse.system.SystemHealthController.State;

@Component
class AiReadiness {
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1)).build();
    private final HttpRequest request;
    private final ObjectMapper mapper;

    AiReadiness(@Value("${AI_PORT:8000}") int port, ObjectMapper mapper) {
        this.mapper = mapper;
        // Fixed internal destination. No browser headers or credentials are forwarded.
        request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health/readiness"))
                .timeout(Duration.ofSeconds(10)).GET().build();
    }

    State check() {
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return State.DOWN;
            }
            var result = mapper.readTree(response.body());
            return result != null && "UP".equals(result.path("status").asString(""))
                    && result.path("milvus").asBoolean(false)
                    && result.path("opensearch").asBoolean(false) ? State.UP : State.DOWN;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return State.UNREACHABLE;
        } catch (IOException unavailable) {
            return State.UNREACHABLE;
        } catch (JacksonException invalidResponse) {
            return State.DOWN;
        }
    }
}
