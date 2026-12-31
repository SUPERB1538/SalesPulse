package com.insurepulse;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "INSUREPULSE_INTEGRATION_TESTS", matches = "true")
class IdentityIntegrationTest {
    private static final String PATH = "/api/v1/auth/identity";
    private static HttpServer keys;
    private static RSAKey signer;
    private static String issuer;

    @LocalServerPort
    int port;
    private final HttpClient client = HttpClient.newHttpClient();

    // Only the discovery of public keys is local to the test. Use the production filter and decoder.
    @DynamicPropertySource
    static void configureIssuer(DynamicPropertyRegistry config) throws IOException, JOSEException {
        signer = new RSAKeyGenerator(2048).keyID("test").generate();
        byte[] jwks = new JWKSet(signer.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        keys = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        keys.createContext("/protocol/openid-connect/certs", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                exchange.getResponseBody().write(jwks);
            }
        });
        keys.start();
        issuer = "http://127.0.0.1:" + keys.getAddress().getPort();
        config.add("insurepulse.oidc.issuer", () -> issuer);
        config.add("insurepulse.oidc.audience", () -> "insurepulse-api");
    }

    @AfterAll
    static void stopKeys() {
        if (keys != null) keys.stop(0);
    }

    @Test
    void returnsOnlyAuthenticatedIdentity() throws Exception {
        var response = request(PATH, sign(claims(), signer));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
        var json = new ObjectMapper().readTree(response.body());
        assertThat(json.size()).isEqualTo(2);
        assertThat(json.path("issuer").asString()).isEqualTo(issuer);
        assertThat(json.path("subject").asString()).isEqualTo("user-a");
        assertUnauthorized(null);
    }

    @Test
    void rejectsMalformedAndUntrustedTokens() throws Exception {
        assertUnauthorized("invalid");
        var other = new RSAKeyGenerator(2048).keyID("test").generate();
        assertUnauthorized(sign(claims(), other));
        assertUnauthorized(sign(claims().issuer("https://other.invalid"), signer));
        assertUnauthorized(sign(claims().audience("insurepulse-web"), signer));
        assertUnauthorized(sign(claims().claim("typ", "ID"), signer));
        assertUnauthorized(sign(claims().subject(" "), signer));
    }

    @Test
    void rejectsExpiredPrematureAndUnboundedTokens() throws Exception {
        assertUnauthorized(sign(claims().expirationTime(Date.from(Instant.now().minusSeconds(5))), signer));
        assertUnauthorized(sign(claims().notBeforeTime(Date.from(Instant.now().plusSeconds(30))), signer));
        assertUnauthorized(sign(claims().expirationTime(null), signer));
    }

    @Test
    void unboundIdentityCannotChooseAnAccountByNameOrQueryString() throws Exception {
        assertThat(request("/api/v1/auth/me", null).statusCode()).isEqualTo(401);
        assertThat(request("/api/v1/auth/me?subject=sales-a", sign(claims(), signer)).statusCode()).isEqualTo(403);
    }

    @Test
    void recordRoutesRequireAuthenticatedAndBoundAccounts() throws Exception {
        for (String path : new String[]{"/api/v1/feedback/drafts",
                "/api/v1/feedback/drafts/517c09a8-b100-40a0-b001-000000000001", "/api/v1/access/records",
                "/api/v1/access/records/517c09a8-b100-40a0-b001-000000000001"}) {
            assertThat(request(path, null).statusCode()).isEqualTo(401);
            assertThat(request(path, sign(claims(), signer)).statusCode()).isEqualTo(403);
        }
    }

    @Test
    void authenticationAloneDoesNotGrantOtherRoutes() throws Exception {
        assertThat(request("/api/v1/restricted", sign(claims(), signer)).statusCode()).isEqualTo(403);
    }

    @Test
    void userJwtDoesNotAuthorizeInternalIngest() throws Exception {
        for (String path : new String[]{"claim", "00000000-0000-0000-0000-000000000000/result",
                "vectors/claim", "vectors/00000000-0000-0000-0000-000000000000/result",
                "vectors/00000000-0000-0000-0000-000000000000/retry",
                "search/claim", "search/00000000-0000-0000-0000-000000000000/result",
                "search/00000000-0000-0000-0000-000000000000/retry",
                "feedback/claim", "feedback/00000000-0000-0000-0000-000000000000/result",
                "feedback/00000000-0000-0000-0000-000000000000/retry"}) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/v1/ingest/" + path))
                    .header("Authorization", "Bearer " + sign(claims(), signer))
                    .header("X-Worker-Key", "wrong")
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        }
    }

    private JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().issuer(issuer).subject("user-a").audience("insurepulse-api")
                .claim("typ", "Bearer").claim("preferred_username", "sales-a")
                .expirationTime(Date.from(Instant.now().plusSeconds(120)));
    }

    private String sign(JWTClaimsSet.Builder claims, RSAKey key) throws JOSEException {
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private void assertUnauthorized(String token) throws Exception {
        var response = request(PATH, token);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate").orElse("")).startsWith("Bearer");
    }

    private HttpResponse<String> request(String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
