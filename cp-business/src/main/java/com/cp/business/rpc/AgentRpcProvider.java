package com.cp.business.rpc;

import com.cp.agent.ChatOrchestrator;
import com.cp.business.web.RequestMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.dubbo.config.annotation.DubboService;
import org.springframework.context.annotation.Profile;

import static com.cp.business.rpc.AgentRpcProtocol.*;

@DubboService
@Profile("agent-provider")
public class AgentRpcProvider implements AgentRpc {
    private final ChatOrchestrator orchestrator;
    private final ObjectMapper json;

    public AgentRpcProvider(ChatOrchestrator orchestrator, ObjectMapper json) {
        this.orchestrator = orchestrator;
        this.json = json;
    }

    @Override
    public String invoke(String payload) {
        var request = decode(json, payload, Request.class);
        return RequestMetrics.withUsage(() -> {
            Object result = switch (request.operation()) {
                case CHECK -> orchestrator.checkInput(request.input());
                case PREPARE -> orchestrator.prepare(request.input(), request.role(), request.progress());
                case MATERIAL -> orchestrator.continueMaterial(request.input(), request.role(), request.material());
                case GENERATE_MATERIAL -> orchestrator.generateMaterial(request.material());
                case SELF_CHECK -> orchestrator.submitSelfCheck(request.input());
                case GROUP -> orchestrator.continueGroup(request.input(), request.role(), request.group());
                case ASSESS -> orchestrator.assess(request.slots());
            };
            return encode(json, new Response(json.valueToTree(result), RequestMetrics.degraded()));
        });
    }
}
