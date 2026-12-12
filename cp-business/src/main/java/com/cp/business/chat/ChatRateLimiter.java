package com.cp.business.chat;

public interface ChatRateLimiter {
    boolean allow(String sessionId);

    default void forgetExpiredWindows() {
    }
}
