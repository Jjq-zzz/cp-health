package com.cp.business.chat;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;

public final class SessionRateLimiter implements ChatRateLimiter {
    private final ConcurrentHashMap<String, ArrayDeque<Long>> requests = new ConcurrentHashMap<>();
    private final Clock clock;

    public SessionRateLimiter(Clock clock) {
        this.clock = clock;
    }

    public boolean allow(String sessionId) {
        long now = clock.millis();
        boolean[] allowed = {false};
        requests.compute(sessionId, (id, timestamps) -> {
            var window = timestamps == null ? new ArrayDeque<Long>() : timestamps;
            prune(window, now);
            if (window.size() < 20) {
                window.addLast(now);
                allowed[0] = true;
            }
            return window;
        });
        return allowed[0];
    }

    public void forgetExpiredWindows() {
        long now = clock.millis();
        requests.keySet().forEach(id -> requests.computeIfPresent(id, (key, window) -> {
            prune(window, now);
            return window.isEmpty() ? null : window;
        }));
    }

    private static void prune(ArrayDeque<Long> window, long now) {
        while (!window.isEmpty() && window.peekFirst() <= now - 60_000) {
            window.removeFirst();
        }
    }
}
