package com.cp.agent.risk;

import com.cp.common.enums.RiskLevel;
import java.util.List;

public record RiskGrade(String grade, String gradeLabel, RiskLevel riskLevel, double wm, double wb,
                        double wl, double g, String pcTwaUsed, List<String> missingInputs,
                        List<String> basisClauses, List<String> measures) {
    public RiskGrade {
        missingInputs = List.copyOf(missingInputs);
        basisClauses = List.copyOf(basisClauses);
        measures = List.copyOf(measures);
    }
}
