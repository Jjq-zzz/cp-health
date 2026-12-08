package com.cp.business.session;

import com.cp.common.enums.Intent;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

public final class InMemorySessionStore implements SessionStore {
    private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(30);
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemorySessionStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Session get(String sessionId) {
        return sessionId == null ? null : sessions.computeIfPresent(sessionId,
                (id, value) -> expired(value, clock.instant()) ? null : value);
    }

    @Override
    public Session create() {
        return create(UUID.randomUUID().toString());
    }

    @Override
    public Session create(String sessionId) {
        Instant now = clock.instant();
        sessions.values().removeIf(value -> expired(value, now));
        var session = new Session(sessionId, null, null, null, Set.of(),
                Intent.UNKNOWN, now, now);
        var existing = sessions.putIfAbsent(sessionId, session);
        return existing == null ? session : existing;
    }

    @Override
    public void save(Session session) {
        sessions.computeIfPresent(session.sessionId(), (key, previous) -> {
            Instant now = clock.instant();
            if (expired(previous, now)) {
                return null;
            }
            return previous.lastAccessAt().equals(session.lastAccessAt()) ? session.touch(now) : previous;
        });
    }

    @Override
    public boolean update(String id, UnaryOperator<Session> change) {
        return sessions.computeIfPresent(id, (key, value) -> expired(value, clock.instant()) ? null
                : change.apply(value).touch(clock.instant())) != null;
    }

    @Override
    public int count() {
        Instant now = clock.instant();
        sessions.values().removeIf(value -> expired(value, now));
        return sessions.size();
    }

    private static boolean expired(Session value, Instant now) {
        return !now.isBefore(value.lastAccessAt().plus(IDLE_TIMEOUT));
    }
}
