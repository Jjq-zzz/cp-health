package com.cp.business.rpc;

import com.cp.agent.extract.RiskSlots;
import com.cp.agent.group.GroupReportAgent;
import com.cp.agent.material.MaterialAgent;
import com.cp.agent.training.TrainingAgent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

final class AgentRpcProtocol {
    enum Operation { CHECK, PREPARE, MATERIAL, GENERATE_MATERIAL, SELF_CHECK, GROUP, ASSESS }

    record Request(Operation operation, String input, String role, TrainingAgent.Progress progress,
                   MaterialAgent.Request material, GroupReportAgent.Data group, RiskSlots slots) {
    }

    record Response(JsonNode result, boolean degraded) {
    }

    static String encode(ObjectMapper json, Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法编码 Agent RPC 消息", exception);
        }
    }

    static <T> T decode(ObjectMapper json, String message, Class<T> type) {
        try {
            return json.readValue(message, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法解码 Agent RPC 消息", exception);
        }
    }

    private AgentRpcProtocol() {
    }
}
