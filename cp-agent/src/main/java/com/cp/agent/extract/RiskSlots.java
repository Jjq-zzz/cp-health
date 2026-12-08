package com.cp.agent.extract;

import com.cp.agent.risk.RiskInput;

public record RiskSlots(String dustType, Double freeSilicaPercent, Double measuredCtwa, String laborIntensity,
                        Double years) {
    public RiskInput toRiskInput() {
        return new RiskInput(dustType, freeSilicaPercent, measuredCtwa, laborIntensity);
    }
}
