package com.insurepulse.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.StringUtils;

@Configuration
public class SecurityConfiguration {
    @Bean
    @Order(1)
    SecurityFilterChain ingestSecurity(HttpSecurity http,
            @Value("${INGEST_WORKER_PASSWORD:}") String secret) throws Exception {
        byte[] expected = secret.getBytes(StandardCharsets.UTF_8);
        return http.securityMatcher("/internal/v1/ingest/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/internal/v1/ingest/claim",
                                "/internal/v1/ingest/{lease}/result",
                                "/internal/v1/ingest/vectors/claim", "/internal/v1/ingest/vectors/{lease}/result",
                                "/internal/v1/ingest/vectors/{lease}/retry",
                                "/internal/v1/ingest/search/claim", "/internal/v1/ingest/search/{lease}/result",
                                "/internal/v1/ingest/search/{lease}/retry",
                                "/internal/v1/ingest/feedback/claim", "/internal/v1/ingest/feedback/{lease}/result",
                                "/internal/v1/ingest/feedback/{lease}/retry")
                        .access((authentication, context) -> {
                            String value = context.getRequest().getHeader("X-Worker-Key");
                            return new AuthorizationDecision(expected.length >= 32 && value != null
                                    && MessageDigest.isEqual(expected, value.getBytes(StandardCharsets.UTF_8)));
                        })
                        .anyRequest().denyAll())
                .build();
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http,
            @Value("${QA_TOOL_PASSWORD:}") String qaSecret) throws Exception {
        byte[] expected = qaSecret.strip().getBytes(StandardCharsets.UTF_8);
        String qaPath = "/internal/v1/qa/threads/{thread}/versions/{version}";
        // Bearer credentials are supplied explicitly. No cookies or login sessions.
        return http
                .csrf(csrf -> csrf.disable())
                .logout(logout -> logout.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
                                "/actuator/health/readiness", "/api/v1/system/health",
                                "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, qaPath + "/grant")
                        .access((authentication, context) -> new AuthorizationDecision(
                                authentication.get() instanceof JwtAuthenticationToken user && user.isAuthenticated()
                                && qaKey(expected, context.getRequest().getHeader("X-QA-Key"))))
                        .requestMatchers(HttpMethod.GET, qaPath + "/scope", qaPath + "/latest",
                                qaPath + "/feedback/{id}/revisions/{revision}",
                                qaPath + "/documents/{id}/versions/{documentVersion}/chunks/{ordinal}")
                        .access((authentication, context) -> new AuthorizationDecision(
                                context.getRequest().getHeader("Authorization") == null
                                && qaKey(expected, context.getRequest().getHeader("X-QA-Key"))))
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/identity", "/api/v1/auth/me",
                                "/api/v1/access/records", "/api/v1/access/records/{id}").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/me/scope", "/api/v1/qa/threads",
                                "/api/v1/qa/threads/{id}").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/qa/threads",
                                "/api/v1/qa/threads/{id}/messages").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/qa/threads/{id}/bindings").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/feedback", "/api/v1/feedback/{id}/revisions",
                                "/api/v1/feedback/indexed", "/api/v1/feedback/{id}/revisions/{revision}/evidence",
                                "/api/v1/feedback/drafts",
                                "/api/v1/feedback/drafts/{id}").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/feedback/drafts",
                                "/api/v1/feedback/drafts/{id}/versions/{version}/publish",
                                "/api/v1/feedback/{id}/revisions/{version}/revise",
                                "/api/v1/feedback/drafts/{id}/versions/{version}/suggestions").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/knowledge-bases",
                                "/api/v1/knowledge-bases/{baseId}/documents",
                                "/api/v1/knowledge-bases/{baseId}/published",
                                "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/download",
                                "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/chunks/{ordinal}",
                                "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/review",
                                "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/knowledge-bases/{baseId}/documents",
                                "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/release",
                                "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.jwt(Customizer.withDefaults()))
                .build();
    }

    private static boolean qaKey(byte[] expected, String supplied) {
        return expected.length >= 32 && supplied != null
                && MessageDigest.isEqual(expected, supplied.getBytes(StandardCharsets.UTF_8));
    }

    @Bean
    JwtDecoder jwtDecoder(@Value("${insurepulse.oidc.issuer}") String issuer,
                          @Value("${insurepulse.oidc.audience}") String audience) {
        // Resolve signing keys lazily so health probes still work when Keycloak is offline.
        var decoder = NimbusJwtDecoder.withJwkSetUri(issuer + "/protocol/openid-connect/certs").build();
        var timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setAllowEmptyExpiryClaim(false);
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(
                timestamps, new JwtIssuerValidator(issuer), new JwtAudienceValidator(audience),
                new JwtClaimValidator<String>("sub", StringUtils::hasText),
                new JwtClaimValidator<String>("typ", "Bearer"::equals)));
        return decoder;
    }
}
