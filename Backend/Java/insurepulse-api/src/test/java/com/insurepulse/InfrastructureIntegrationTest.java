package com.insurepulse;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.flywaydb.core.Flyway;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "AI_PORT=1")
@EnabledIfEnvironmentVariable(named = "INSUREPULSE_INTEGRATION_TESTS", matches = "true")
class InfrastructureIntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper mapper;

    @Test
    void migrationIsCurrent(@Autowired Flyway flyway, @Autowired DSLContext sql) {
        flyway.validate();
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(flyway.info().current()).isNotNull();
        assertThat(sql.fetchValue("select current_schema()")).isEqualTo("insurepulse");
    }

    @Test
    @Transactional
    void jooqAndJdbcUseTheSameTransaction(@Autowired DSLContext sql, @Autowired JdbcTemplate jdbc) {
        // This flag lasts only for the current transaction and needs no business tables.
        sql.fetchValue("select set_config('insurepulse.test_marker', 'shared', true)");
        String marker = jdbc.queryForObject(
                "select current_setting('insurepulse.test_marker', true)", String.class);
        assertThat(marker).isEqualTo("shared");
    }

    @Test
    void healthAndProbesAreUpWithoutInternalDetails() throws Exception {
        for (String suffix : new String[]{"", "/liveness", "/readiness"}) {
            JsonNode body = getJson("/actuator/health" + suffix);
            assertThat(body.path("status").asString()).isEqualTo("UP");
            assertThat(body.has("components")).isFalse();
            assertThat(body.has("details")).isFalse();
        }
    }

    @Test
    void messagesRequireBearerAuthentication() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port +
                "/api/v1/qa/threads/" + java.util.UUID.randomUUID() + "/messages"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void localOpenApiIsAvailable() throws Exception {
        JsonNode document = getJson("/v3/api-docs");
        assertThat(document.path("openapi").asString()).startsWith("3.");
        assertThat(document.path("paths").has("/actuator/health")).isTrue();
        assertThat(document.path("paths").has("/api/v1/system/health")).isTrue();
        assertThat(document.path("paths").toString()).doesNotContain("/internal/");
        Files.writeString(Path.of("target", "openapi.json"), document.toString());
    }

    @Test
    void unavailableAiDoesNotHideApiReadiness() throws Exception {
        var request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/v1/system/health"))
                .timeout(Duration.ofSeconds(14)).GET().build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(503);
        var report = mapper.readTree(response.body());
        assertThat(report.path("api").path("status").asString()).isEqualTo("UP");
        assertThat(report.path("ai").path("status").asString()).isEqualTo("UNREACHABLE");
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    }

    private JsonNode getJson(String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .GET().build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return mapper.readTree(response.body());
    }
}
