package com.cp.common.envelope;

import com.cp.common.enums.RiskLevel;

import java.util.List;

public record AgentEnvelope(
        String agent,
        String answer,
        List<Citation> citations,
        List<Action> actions,
        RiskLevel riskLevel,
        String disclaimer,
        List<String> safetyFlags
) {
}
