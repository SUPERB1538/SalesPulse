package com.insurepulse.qa;

import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Atomic sliding window and expiring connection leases shared by all API instances. */
@Component
class QaConnections {
    record Lease(String key, String id) {}

    private static final DefaultRedisScript<Long> OPEN = new DefaultRedisScript<>("""
            local t = redis.call('TIME')
            local now = t[1] * 1000 + math.floor(t[2] / 1000)
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now)
            redis.call('ZREMRANGEBYSCORE', KEYS[2], '-inf', now - 60000)
            if redis.call('ZCARD', KEYS[1]) >= 2 or redis.call('ZCARD', KEYS[2]) >= 10 then
                return 0
            end
            redis.call('ZADD', KEYS[1], now + 30000, ARGV[1])
            redis.call('PEXPIRE', KEYS[1], 30000)
            redis.call('ZADD', KEYS[2], now, ARGV[1])
            redis.call('PEXPIRE', KEYS[2], 60000)
            return 1
            """, Long.class);
    private final StringRedisTemplate redis;

    QaConnections(StringRedisTemplate redis) {
        this.redis = redis;
    }

    Lease open(QaGrants.Context ctx) {
        String prefix = "insurepulse:qa:{" + ctx.tenantId() + ":" + ctx.accountId() + "}:";
        var lease = new Lease(prefix + "streams", UUID.randomUUID().toString());
        try {
            Long ok = redis.execute(OPEN, List.of(lease.key(), prefix + "rate"), lease.id());
            if (ok == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            if (ok == 0) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            return lease;
        } catch (DataAccessException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    void release(Lease lease) {
        try {
            redis.opsForZSet().remove(lease.key(), lease.id());
        } catch (DataAccessException ignored) {
            // The individual lease expires even if another stream extends the key TTL.
        }
    }
}
