package com.cp.business.chat;

import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
@Profile("distributed")
final class RedisChatRateLimiter implements ChatRateLimiter {
    private static final DefaultRedisScript<Long> ALLOW = new DefaultRedisScript<>("""
            local clock = redis.call('TIME')
            local now = clock[1] * 1000 + math.floor(clock[2] / 1000)
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - 60000)
            if redis.call('ZCARD', KEYS[1]) >= 20 then return 0 end
            redis.call('ZADD', KEYS[1], now, ARGV[1])
            redis.call('PEXPIRE', KEYS[1], 60000)
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;

    RedisChatRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean allow(String sessionId) {
        return Long.valueOf(1).equals(redis.execute(ALLOW, List.of("cp:rate:" + sessionId), UUID.randomUUID().toString()));
    }
}
