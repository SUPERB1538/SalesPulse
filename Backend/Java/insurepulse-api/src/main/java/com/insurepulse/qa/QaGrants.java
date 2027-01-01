package com.insurepulse.qa;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Opaque, read-only delegation. Redis holds no bearer JWT, question, source text or list of hits. */
@Component
class QaGrants {
    record Context(UUID tenantId, UUID accountId, UUID membershipId, UUID threadId,
                   int version, UUID baseId, String scopeCode, Instant expiresAt) {}
    record Grant(String token, Instant expiresAt) {
        @Override public String toString() { return "QA grant [redacted]"; }
    }

    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    QaGrants(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    Grant issue(Context context) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        Duration remaining = Duration.between(Instant.now(), context.expiresAt());
        if (remaining.toMillis() <= 0) throw denied();
        try {
            redis.opsForValue().set(key(token), json.writeValueAsString(context), remaining);
            return new Grant(token, context.expiresAt());
        } catch (DataAccessException | JacksonException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    Context read(String token, UUID thread, int version) {
        if (token == null || !token.matches("[0-9a-f]{64}")) throw denied();
        try {
            String stored = redis.opsForValue().get(key(token));
            if (stored == null) throw denied();
            Context ctx = json.readValue(stored, Context.class);
            if (ctx == null || ctx.tenantId() == null || ctx.accountId() == null || ctx.membershipId() == null
                    || ctx.baseId() == null || ctx.expiresAt() == null) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
            if (!thread.equals(ctx.threadId()) || version != ctx.version()
                    || !Instant.now().isBefore(ctx.expiresAt())) throw denied();
            return ctx;
        } catch (DataAccessException | JacksonException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    void revoke(String token) {
        try {
            redis.delete(key(token));
        } catch (DataAccessException ignored) {
            // The grant already has a hard deadline of at most 60 seconds.
        }
    }

    private static String key(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return "insurepulse:qa:grant:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
