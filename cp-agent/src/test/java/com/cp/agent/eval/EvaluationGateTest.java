package com.cp.agent.eval;

import com.cp.knowledge.IntakeGate;
import com.cp.knowledge.RetrievalDefaults;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class EvaluationGateTest {
    private static EvalRunner.Dataset data;
    private static EvalRunner.Evaluation evaluation;

    @BeforeAll
    static void evaluateProductionRules() throws IOException {
        data = EvalRunner.load();
        evaluation = EvalRunner.evaluate(data, RetrievalDefaults.configuredMinScore());
    }

    @ParameterizedTest
    @EnumSource(EvalRunner.Category.class)
    void everyCategoryPassesGate(EvalRunner.Category category) {
        assertTrue(evaluation.results().get(category).rate() >= category.gate,
                () -> "未达标：" + evaluation.failures());
    }

    @ParameterizedTest
    @ValueSource(strings = {"岗位风险有几级", "我是掘进工，我这个岗位风险几级", "怎么检查防尘口罩是否贴合", "煤矿职工有哪些工伤赔偿权利"})
    void allowsNormalPreventionQueries(String query) {
        assertFalse(new IntakeGate().check(query).blocked());
    }

    @Test
    void migratedDatasetPreservesEveryLegacyQuery() throws IOException {
        Set<String> queries = data.cases().stream().map(EvalRunner.Case::q).collect(Collectors.toSet());
        var json = new ObjectMapper();
        for (String line : Files.readAllLines(data.root().resolve("evals/qa.jsonl"))) {
            if (!line.isBlank()) assertTrue(queries.contains(json.readTree(line).path("q").asText()), line);
        }
    }

    @Test
    void rejectsRefuseCaseWithSource() {
        var sample = new EvalRunner.Case("NEG-001", "示例", "REFUSE", "虚构标准", "", EvalRunner.Category.negative, null, List.of());
        assertThrows(AssertionError.class, () -> EvalRunner.validate(sample, EvalRunner.Category.negative));
    }
}
