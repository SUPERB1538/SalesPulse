package com.insurepulse.qa;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QaGrantsTest {
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final ObjectMapper json = new ObjectMapper();
    private final QaGrants grants;
    private final UUID thread = UUID.randomUUID();

    QaGrantsTest() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(values);
        grants = new QaGrants(redis, json);
    }

    private QaGrants.Context context(Instant expiry) {
        return new QaGrants.Context(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                thread, 1, UUID.randomUUID(), "A0", expiry);
    }

    @Test
    void grantExpiresEvenIfRedisStillHasTheKey() {
        var ctx = context(Instant.now().plusSeconds(30));
        var grant = grants.issue(ctx);
        assertThat(grant.toString()).doesNotContain(grant.token());
        verify(values).set(argThat(key -> !key.contains(grant.token())), eq(json.writeValueAsString(ctx)),
                argThat((Duration ttl) -> ttl.toMillis() > 0 && ttl.compareTo(Duration.ofSeconds(30)) <= 0));
        when(values.get(anyString())).thenReturn(json.writeValueAsString(context(Instant.EPOCH)));
        assertThatThrownBy(() -> grants.read(grant.token(), thread, 1))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
        assertThatThrownBy(() -> grants.issue(context(Instant.EPOCH))).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void missingOrUnavailableRedisDoesNotBypassDelegation() {
        var grant = grants.issue(context(Instant.now().plusSeconds(30)));
        when(values.get(anyString())).thenReturn(null, "null", "invalid")
                .thenThrow(new RedisConnectionFailureException("offline"));
        for (int status : new int[]{403, 503, 503, 503}) {
            assertThatThrownBy(() -> grants.read(grant.token(), thread, 1))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(status));
        }
    }
}
