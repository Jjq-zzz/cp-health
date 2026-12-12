package com.cp.business.session;

import com.cp.agent.extract.RiskSlots;
import com.cp.agent.group.GroupReportAgent;
import com.cp.agent.material.MaterialAgent;
import com.cp.agent.training.TrainingAgent;
import com.cp.common.enums.Intent;

import java.time.Instant;
import java.util.Set;

public record Session(String sessionId, String role, RiskSlots collectedSlots, String pendingField,
                      Set<String> unknownFields, Intent lastIntent, Instant createdAt, Instant lastAccessAt,
                      TrainingAgent.Progress trainingProgress, MaterialAgent.Request materialRequest,
                      GroupReportAgent.Data groupData) {
    public Session {
        unknownFields = Set.copyOf(unknownFields);
    }

    public Session(String sessionId, String role, RiskSlots slots, String pending, Set<String> unknown, Intent intent,
                   Instant createdAt, Instant lastAccessAt) {
        this(sessionId, role, slots, pending, unknown, intent, createdAt, lastAccessAt, null, null, null);
    }

    public Session withTraining(TrainingAgent.Progress progress) {
        return new Session(sessionId, role, collectedSlots, pendingField, unknownFields, lastIntent, createdAt,
                lastAccessAt, progress, materialRequest, groupData);
    }

    public Session withMaterial(MaterialAgent.Request request) {
        return new Session(sessionId, role, collectedSlots, pendingField, unknownFields, lastIntent, createdAt,
                lastAccessAt, trainingProgress, request, groupData);
    }

    public Session withGroup(GroupReportAgent.Data data) {
        return new Session(sessionId, role, collectedSlots, pendingField, unknownFields, lastIntent, createdAt,
                lastAccessAt, trainingProgress, materialRequest, data);
    }

    public Session advance(String role, RiskSlots slots, String pending, Set<String> unknown, Intent intent) {
        return new Session(sessionId, role, slots, pending, unknown, intent, createdAt, lastAccessAt, trainingProgress,
                materialRequest, groupData);
    }

    Session touch(Instant now) {
        return new Session(sessionId, role, collectedSlots, pendingField, unknownFields, lastIntent, createdAt, now,
                trainingProgress, materialRequest, groupData);
    }
}
