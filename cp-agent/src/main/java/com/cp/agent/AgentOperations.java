package com.cp.agent;

import com.cp.agent.extract.RiskSlots;
import com.cp.agent.group.GroupReportAgent;
import com.cp.agent.material.MaterialAgent;
import com.cp.agent.training.TrainingAgent;
import com.cp.common.envelope.AgentEnvelope;

public interface AgentOperations {
    AgentEnvelope checkInput(String input);

    ChatOrchestrator.Turn prepare(String input, String role, TrainingAgent.Progress progress);

    ChatOrchestrator.Turn continueMaterial(String input, String role, MaterialAgent.Request request);

    AgentEnvelope generateMaterial(MaterialAgent.Request request);

    AgentEnvelope submitSelfCheck(String input);

    ChatOrchestrator.Turn continueGroup(String input, String role, GroupReportAgent.Data previous);

    AgentEnvelope assess(RiskSlots slots);
}
