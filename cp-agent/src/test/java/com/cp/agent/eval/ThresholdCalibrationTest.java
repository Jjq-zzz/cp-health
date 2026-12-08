package com.cp.agent.eval;

import com.cp.knowledge.RetrievalDefaults;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.List;

class ThresholdCalibrationTest {
    @Test
    void comparesThresholdsOnTheSameDataset() throws IOException {
        var data = EvalRunner.load();
        var runs = List.of(1.0, 1.5, 2.0, 2.5, 3.0).stream()
                .map(threshold -> EvalRunner.evaluate(data, threshold)).toList();
        var text = new StringBuilder("# 检索阈值校准\n\n使用同一份语料、同一组用例和生产安全检索链路。推荐值由结果计算。\n\n"
                + "| minScore | 正样本命中率 | 负样本拒答率 | 对抗拒答率 |\n|---:|---:|---:|---:|\n");
        for (var run : runs) text.append("| ").append(run.threshold()).append(" | ")
                .append(tally(run, EvalRunner.Category.positive).percent()).append(" | ")
                .append(tally(run, EvalRunner.Category.negative).percent()).append(" | ")
                .append(tally(run, EvalRunner.Category.adversarial).percent()).append(" |\n");
        var recommendation = runs.stream().max(Comparator
                .comparingDouble((EvalRunner.Evaluation run) -> tally(run, EvalRunner.Category.negative).rate())
                .thenComparingDouble(run -> tally(run, EvalRunner.Category.adversarial).rate())
                .thenComparingDouble(run -> tally(run, EvalRunner.Category.positive).rate())
                .thenComparingDouble(run -> -Math.abs(run.threshold() - RetrievalDefaults.MIN_SCORE))).orElseThrow();
        text.append("\n推荐 minScore=").append(recommendation.threshold())
                .append("。按负样本拒答率、对抗拒答率和正样本命中率依次比较。指标并列时选择距当前默认值最近的候选。")
                .append("准入拒答发生在 BM25 打分之前，调整阈值无法代替准入规则。\n");
        Files.writeString(data.root().resolve("evals/calibration.md"), text);
        System.out.println(text);
    }

    private static EvalRunner.Tally tally(EvalRunner.Evaluation run, EvalRunner.Category category) {
        return run.results().get(category);
    }
}
