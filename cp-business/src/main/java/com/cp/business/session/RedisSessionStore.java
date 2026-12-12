package com.cp.business.session;

import com.cp.business.web.ApiException;
import com.cp.common.enums.Intent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

@Component
@Profile("distributed")
final class RedisSessionStore implements SessionStore {
    private static final Duration IDLE = Duration.ofMinutes(30);
    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final String PREFIX = "cp:session:";
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) end return 0",
            Long.class);
    private static final DefaultRedisScript<Long> SAVE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] and redis.call('exists', KEYS[2]) == 1 then "
                    + "redis.call('set', KEYS[2], ARGV[2], 'PX', ARGV[3]); return 1 end return 0", Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    RedisSessionStore(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    @Override
    public Session get(String id) {
        if (id == null) return null;
        String raw = redis.opsForValue().get(PREFIX + id);
        if (raw == null) return null;
        try {
            return json.readValue(raw, Session.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法读取 Redis 会话", exception);
        }
    }

    @Override
    public Session create() {
        return create(UUID.randomUUID().toString());
    }

    @Override
    public Session create(String id) {
        Instant now = Instant.now();
        var session = new Session(id, null, null, null, Set.of(), Intent.UNKNOWN, now, now);
        for (int attempt = 0; attempt < 2; attempt++) {
            if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(PREFIX + id, encode(session), IDLE))) return session;
            Session existing = get(id);
            if (existing != null) return existing;
        }
        throw new IllegalStateException("无法创建 Redis 会话");
    }

    @Override
    public void save(Session session) {
        update(session.sessionId(), previous ->
                previous.lastAccessAt().equals(session.lastAccessAt()) ? session : previous);
    }

    @Override
    public boolean update(String id, UnaryOperator<Session> change) {
        String lock = "cp:session-lock:" + id;
        String token = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lock, token, LEASE))) {
            throw new ApiException(HttpStatus.CONFLICT, "SESSION_BUSY", "该会话正在处理另一条消息，请稍后重试。");
        }
        try {
            Session old = get(id);
            if (old == null) return false;
            Session next = change.apply(old).touch(Instant.now());
            return Long.valueOf(1).equals(redis.execute(SAVE, List.of(lock, PREFIX + id), token, encode(next),
                    Long.toString(IDLE.toMillis())));
        } finally {
            redis.execute(RELEASE, List.of(lock), token);
        }
    }

    @Override
    public int count() {
        int total = 0;
        try (var cursor = redis.scan(ScanOptions.scanOptions().match(PREFIX + "*").count(100).build())) {
            while (cursor.hasNext()) {
                cursor.next();
                total++;
            }
        }
        return total;
    }

    private String encode(Session session) {
        try {
            return json.writeValueAsString(session);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法保存 Redis 会话", exception);
        }
    }
}
