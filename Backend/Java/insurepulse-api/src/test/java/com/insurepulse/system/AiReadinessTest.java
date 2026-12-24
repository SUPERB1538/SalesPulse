package com.insurepulse.system;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import com.insurepulse.system.SystemHealthController.State;

import static org.assertj.core.api.Assertions.assertThat;

class AiReadinessTest {
    @Test
    void distinguishesUnhealthyInvalidAndUnreachableResponses() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var client = new AiReadiness(server.getAddress().getPort(), new ObjectMapper());
        var messages = new String[] {
                "{\"status\":\"UP\",\"milvus\":true,\"opensearch\":true}",
                "{\"status\":\"UP\",\"milvus\":true,\"opensearch\":false}",
                "invalid", "private upstream error"
        };
        var index = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/health/readiness", exchange -> {
            int n = index.getAndIncrement();
            byte[] body = messages[n].getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(n == 3 ? 503 : 200, body.length);
            try (var stream = exchange.getResponseBody()) {
                stream.write(body);
            }
        });
        server.start();
        try {
            assertThat(client.check()).isEqualTo(State.UP);
            assertThat(client.check()).isEqualTo(State.DOWN);
            assertThat(client.check()).isEqualTo(State.DOWN);
            assertThat(client.check()).isEqualTo(State.DOWN);
        } finally {
            server.stop(0);
        }
        assertThat(client.check()).isEqualTo(State.UNREACHABLE);
    }
}
