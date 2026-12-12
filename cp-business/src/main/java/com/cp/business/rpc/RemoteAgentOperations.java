package com.cp.business.rpc;

import com.cp.agent.AgentOperations;
import com.cp.agent.ChatOrchestrator.Turn;
import com.cp.agent.extract.RiskSlots;
import com.cp.agent.group.GroupReportAgent;
import com.cp.agent.material.MaterialAgent;
import com.cp.agent.training.TrainingAgent;
import com.cp.business.web.RequestMetrics;
import com.cp.common.envelope.AgentEnvelope;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.dubbo.config.annotation.DubboReference;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import static com.cp.business.rpc.AgentRpcProtocol.*;

@Component
@Primary
@Profile("distributed")
public class RemoteAgentOperations implements AgentOperations {
    private final ObjectMapper json;

    @DubboReference(retries = 0, timeout = 65000, url = "${cp.agent.rpc-url:}")
    private AgentRpc rpc;

    public RemoteAgentOperations(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public AgentEnvelope checkInput(String input) {
        return call(new Request(Operation.CHECK, input, null, null, null, null, null), AgentEnvelope.class);
    }

    @Override
    public Turn prepare(String input, String role, TrainingAgent.Progress progress) {
        return call(new Request(Operation.PREPARE, input, role, progress, null, null, null), Turn.class);
    }

    @Override
    public Turn continueMaterial(String input, String role, MaterialAgent.Request request) {
        return call(new Request(Operation.MATERIAL, input, role, null, request, null, null), Turn.class);
    }

    @Override
    public AgentEnvelope generateMaterial(MaterialAgent.Request request) {
        return call(new Request(Operation.GENERATE_MATERIAL, null, null, null, request, null, null), AgentEnvelope.class);
    }

    @Override
    public AgentEnvelope submitSelfCheck(String input) {
        return call(new Request(Operation.SELF_CHECK, input, null, null, null, null, null), AgentEnvelope.class);
    }

    @Override
    public Turn continueGroup(String input, String role, GroupReportAgent.Data previous) {
        return call(new Request(Operation.GROUP, input, role, null, null, previous, null), Turn.class);
    }

    @Override
    public AgentEnvelope assess(RiskSlots slots) {
        return call(new Request(Operation.ASSESS, null, null, null, null, null, slots), AgentEnvelope.class);
    }

    private <T> T call(Request request, Class<T> type) {
        var reply = decode(json, rpc.invoke(encode(json, request)), Response.class);
        if (reply.degraded()) RequestMetrics.markDegraded();
        return json.convertValue(reply.result(), type);
    }
}
