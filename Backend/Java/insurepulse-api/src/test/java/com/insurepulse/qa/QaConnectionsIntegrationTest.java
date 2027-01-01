package com.insurepulse.qa;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "AI_PORT=1")
@EnabledIfEnvironmentVariable(named = "INSUREPULSE_INTEGRATION_TESTS", matches = "true")
class QaConnectionsIntegrationTest {
    private final UUID tenant = UUID.randomUUID();

    private QaGrants.Context actor() {
        return new QaGrants.Context(tenant, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                1, UUID.randomUUID(), "A0", Instant.now().plusSeconds(60));
    }

    @Test
    void admissionUsesExpiringIndependentAccountWindows(@Autowired QaConnections connections,
                                                        @Autowired StringRedisTemplate redis) {
        var first = actor();
        var second = actor();
        var lease = connections.open(first);
        var parallel = connections.open(first);
        assertThat(redis.getExpire(lease.key())).isBetween(1L, 30L);
        assertThatThrownBy(() -> connections.open(first)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(429));
        connections.release(lease);
        connections.release(lease);
        assertThat(redis.opsForZSet().size(parallel.key())).isEqualTo(1);
        connections.release(parallel);
        assertThat(redis.hasKey(lease.key())).isFalse();
        for (int i = 0; i < 8; i++) connections.release(connections.open(first));
        assertThatThrownBy(() -> connections.open(first)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(429));
        var independent = connections.open(second);
        assertThat(independent.key()).isNotEqualTo(lease.key());
        connections.release(independent);
        for (var ctx : java.util.List.of(first, second)) {
            String rate = "insurepulse:qa:{" + tenant + ":" + ctx.accountId() + "}:rate";
            assertThat(redis.getExpire(rate)).isBetween(1L, 60L);
            redis.delete(rate);
        }
    }
}
