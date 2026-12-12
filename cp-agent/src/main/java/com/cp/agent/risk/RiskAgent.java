package com.cp.agent.risk;

import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.Action;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.envelope.Citation;
import com.cp.knowledge.CitationService;
import com.cp.knowledge.ClauseChunk;
import com.cp.knowledge.Hit;
import com.cp.knowledge.StandardsLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class RiskAgent {
    private static final String MONITORING_STANDARD = "GBZ 188-2025";
    private static final String UNGRADED_CLAUSE = MONITORING_STANDARD + " A.10";
    private static final String OTHER_DUST_CLAUSE = MONITORING_STANDARD + " 6.4.2.3";
    private static final Map<String, String> INPUT_LABELS = Map.of(
            "freeSilicaPercent", "游离二氧化硅含量",
            "measuredCtwa", "实测粉尘浓度",
            "laborIntensity", "劳动强度等级",
            "dustType", "粉尘种类");

    private final RiskGradingService grading;
    private final Map<String, ClauseChunk> clauses;
    private final CitationService citationService = new CitationService();

    public RiskAgent(RiskGradingService grading, List<ClauseChunk> chunks) {
        this.grading = grading;
        this.clauses = chunks.stream().collect(Collectors.toUnmodifiableMap(
                chunk -> chunk.std() + " " + chunk.clause(), Function.identity(), (first, second) -> first));
    }

    public static RiskAgent load(Path dataDirectory) throws IOException {
        return new RiskAgent(new RiskGradingService(RiskParameters.load(dataDirectory.resolve("params.json"))),
                new StandardsLoader(dataDirectory.resolve("standards")).load());
    }

    public AgentEnvelope assess(RiskInput input) {
        RiskGrade result = grading.grade(input);
        boolean ungraded = RiskGradingService.UNDETERMINED.equals(result.grade());
        ExamSchedule exam = examSchedule(input, result);
        List<String> basis = new ArrayList<>();
        if (!exam.clause().isEmpty()) {
            basis.add(exam.clause());
            if (ungraded) {
                basis.add(UNGRADED_CLAUSE);
            }
        }
        basis.addAll(result.basisClauses());
        List<Citation> citations = basis.stream().distinct()
                .filter(reference -> !ungraded || !reference.startsWith("GBZ 2.1-2019 "))
                .map(this::citation).filter(java.util.Objects::nonNull).limit(4).toList();

        String reason = result.missingInputs().isEmpty() ? "适用限值还需核对"
                : "还需核对" + result.missingInputs().stream().map(INPUT_LABELS::get).collect(Collectors.joining("、"));
        String conclusion = ungraded ? "这个岗位暂时不能分级，" + reason
                : "这个岗位的粉尘作业分级是" + result.grade() + "级（" + result.gradeLabel() + "）";
        String next = result.measures().isEmpty() ? "请向单位职业卫生负责人了解岗位防护措施"
                : ungraded ? result.measures().get(0) : "下一步请和单位确认防护措施，包括" + String.join("、", result.measures());
        String answer = conclusion + "。" + exam.message() + "。" + next
                + "。如果已出现症状，请到职业病诊断机构咨询。";

        // 未分级时 Wm/Wb/Wl/G 尚未参与计算，是 -1 哨兵值，不能当成事实展示
        Map<String, String> facts = new java.util.LinkedHashMap<>();
        facts.put("grade", result.grade());
        facts.put("gradeLabel", result.gradeLabel());
        if (!ungraded) {
            facts.put("wm", display(result.wm()));
            facts.put("wb", display(result.wb()));
            facts.put("wl", display(result.wl()));
            facts.put("g", display(result.g()));
        }
        facts.put("pcTwa", result.pcTwaUsed());
        facts.put("examInterval", exam.interval());
        facts.put("dustType", input.dustType() == null ? "" : input.dustType());

        return new AgentEnvelope("risk", answer, citations,
                List.of(new Action("open_selfcheck", "做个症状自查")), result.riskLevel(), Disclaimer.of(),
                ungraded ? List.of("no_diagnosis", "insufficient_input") : List.of("no_diagnosis"),
                Map.copyOf(facts));
    }

    private Citation citation(String reference) {
        // 官方 A.10 与本地摘录措辞不一致，其他无机粉尘周期在本地摘录中缺失。
        if (UNGRADED_CLAUSE.equals(reference)) {
            return new Citation(MONITORING_STANDARD, "A.10", "条款摘要：作业未分级或分级结果无效时，检查周期按Ⅱ级及以上执行。");
        }
        if (OTHER_DUST_CLAUSE.equals(reference)) {
            return new Citation(MONITORING_STANDARD, "6.4.2.3",
                    "条款摘要：其他致尘肺病的无机粉尘作业，Ⅰ级及以下的常规在岗周期为4年，Ⅱ级及以上为2～3年。");
        }
        ClauseChunk chunk = clauses.get(reference);
        return chunk == null ? null : citationService.toCitation(new Hit(chunk, 0));
    }

    private ExamSchedule examSchedule(RiskInput input, RiskGrade result) {
        boolean ungraded = RiskGradingService.UNDETERMINED.equals(result.grade());
        String dust = grading.effectiveDust(input);
        if (dust == null && "SILICA".equals(input.dustType()) && input.freeSilicaPercent() == null) {
            return new ExamSchedule("1年", MONITORING_STANDARD + " 6.1.2.3",
                    "若检测报告确认是矽尘，因未分级而从严，常规在岗检查每1年一次");
        }
        if (dust == null) {
            return new ExamSchedule("", "", "请先核对粉尘种类和游离二氧化硅含量，再确认在岗检查周期");
        }
        boolean low = "0".equals(result.grade()) || "I".equals(result.grade());
        String interval = switch (dust) {
            case "SILICA" -> low ? "2年" : "1年";
            case "COAL" -> low ? "3年" : "2年";
            default -> low ? "4年" : ungraded ? "2年" : "2～3年";
        };
        String clause = switch (dust) {
            case "SILICA" -> MONITORING_STANDARD + " 6.1.2.3";
            case "COAL" -> MONITORING_STANDARD + " 6.2.2.3";
            default -> OTHER_DUST_CLAUSE;
        };
        String prefix = ungraded ? "因未分级而从严，" : "";
        return new ExamSchedule(interval, clause, prefix + "常规在岗检查每" + interval + "一次");
    }

    private static String display(double value) {
        return Double.toString(value);
    }

    private record ExamSchedule(String interval, String clause, String message) {
    }
}
