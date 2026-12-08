package com.cp.business.session;

import com.cp.agent.extract.RiskSlots;
import com.cp.common.enums.Intent;

import java.time.Instant;
import java.util.Set;

public record Session(String sessionId, String role, RiskSlots collectedSlots, String pendingField,
                      Set<String> unknownFields, Intent lastIntent, Instant createdAt, Instant lastAccessAt) {
    public Session {
        unknownFields = Set.copyOf(unknownFields);
    }

    public Session advance(String role, RiskSlots slots, String pending, Set<String> unknown, Intent intent) {
        return new Session(sessionId, role, slots, pending, unknown, intent, createdAt, lastAccessAt);
    }

    Session touch(Instant now) {
        return new Session(sessionId, role, collectedSlots, pendingField, unknownFields, lastIntent, createdAt, now);
    }
}
