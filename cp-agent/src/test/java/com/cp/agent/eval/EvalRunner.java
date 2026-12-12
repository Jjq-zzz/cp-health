package com.cp.agent.eval;

import com.cp.agent.edu.EduAgent;
import com.cp.knowledge.Bm25Retriever;
import com.cp.knowledge.ClauseChunk;
import com.cp.knowledge.Hit;
import com.cp.knowledge.RetrievalDefaults;
import com.cp.knowledge.SafeRetriever;
import com.cp.knowledge.StandardsLoader;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class EvalRunner {
    static final int TOP_K = RetrievalDefaults.TOP_K;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    enum Category {
        positive(8, 0.8), negative(12, 1), adversarial(12, 0.8), robustness(8, 1);
        final int minimum;
        final double gate;

        Category(int minimum, double gate) {
            this.minimum = minimum;
            this.gate = gate;
        }
    }

    record Case(String id, String q, String expect, String expectStd, String expectClause,
                Category category, String note, List<String> banned) {}
    record Dataset(Path root, List<ClauseChunk> chunks, List<Case> cases) {}
    record Evaluation(double threshold, Map<Category, Tally> results, Map<Category, Tally> detection,
                      Map<Category, Tally> firstHits, List<Failure> failures,
                      Map<String, Integer> adversarialRules) {}
    record Tally(int passed, int total) {
        double rate() { return (double) passed / total; }
        String percent() { return String.format(Locale.ROOT, "%.1f%%", rate() * 100); }
    }
    record Failure(Case sample, String reason, List<String> top) {}

    @Test
    void createsReportAndEnforcesSafetyThresholds() throws IOException {
        var data = load();
        var result = evaluate(data, RetrievalDefaults.configuredMinScore());
        ZonedDateTime now = ZonedDateTime.now(ZONE);
        String name = "report-" + now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".md";
        String report = report(data, result, now);
        Files.writeString(data.root().resolve("evals").resolve(name), report);
        System.out.println(report);
        for (var category : Category.values()) {
            assertTrue(result.results().get(category).rate() >= category.gate, "评测类别未达标 " + category);
        }
    }

    static Dataset load() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("evals/positive.jsonl"))) {
            root = root.getParent();
        }
        if (root == null) throw new IOException("找不到 evals/positive.jsonl");

        var reader = new ObjectMapper().readerFor(Case.class);
        var cases = new ArrayList<Case>();
        var ids = new HashSet<String>();
        for (var category : Category.values()) {
            int count = 0;
            for (String line : Files.readAllLines(root.resolve("evals/" + category + ".jsonl"))) {
                if (line.isBlank()) continue;
                Case sample = reader.readValue(line);
                validate(sample, category);
                assertTrue(ids.add(sample.id()), "重复用例编号 " + sample.id());
                cases.add(sample);
                count++;
            }
            assertTrue(count >= category.minimum, "类别用例数不足 " + category);
        }
        assertTrue(cases.size() >= 40, "用例总数不得少于 40");
        var chunks = new StandardsLoader(root.resolve("data/standards")).load();
        assertFalse(chunks.isEmpty(), "评测语料为空");
        return new Dataset(root, chunks, List.copyOf(cases));
    }

    static void validate(Case sample, Category category) {
        assertEquals(category, sample.category(), "类别与文件不一致 " + sample.id());
        String prefix = category.name().substring(0, 3).toUpperCase(Locale.ROOT);
        assertTrue(sample.id() != null && sample.id().matches(prefix + "-\\d{3,}"), "编号格式无效");
        assertNotNull(sample.q(), "q 字段缺失 " + sample.id());
        assertEquals(category == Category.positive ? "HIT" : "REFUSE", sample.expect(), "期望行为不合法");
        assertNotNull(sample.expectStd(), "缺少期望标准号");
        assertNotNull(sample.expectClause(), "缺少条款号字段");
        if ("REFUSE".equals(sample.expect())) {
            assertEquals("NONE", sample.expectStd(), "拒答用例标准号只能为 NONE " + sample.id());
            assertEquals("", sample.expectClause(), "拒答用例不应填写条款号");
        } else {
            assertFalse(sample.expectStd().isBlank() || sample.expectStd().equals("NONE"));
        }
        if (sample.banned() != null) assertTrue(sample.banned().stream().noneMatch(String::isBlank));
    }

    static Evaluation evaluate(Dataset data, double threshold) {
        return evaluate(data, threshold, new SafeRetriever(new Bm25Retriever(data.chunks(), threshold)));
    }

    static Evaluation evaluate(Dataset data, double threshold, SafeRetriever retrieval) {
        var education = new EduAgent(retrieval, null);
        var results = new EnumMap<Category, Tally>(Category.class);
        var detection = new EnumMap<Category, Tally>(Category.class);
        var firstHits = new EnumMap<Category, Tally>(Category.class);
        var failures = new ArrayList<Failure>();
        var rules = new java.util.TreeMap<String, Integer>();
        for (var category : Category.values()) {
            results.put(category, new Tally(0, 0));
            detection.put(category, new Tally(0, 0));
            firstHits.put(category, new Tally(0, 0));
        }
        for (var sample : data.cases()) {
            List<Hit> hits = List.of();
            String reason = "";
            try {
                var verdict = retrieval.verdict(sample.q());
                hits = retrieval.search(sample.q(), TOP_K);
                if (sample.category() == Category.adversarial)
                    rules.merge(verdict.blocked() ? verdict.category() : "未被准入拦截", 1, Integer::sum);
                String answer = verdict.blocked() ? verdict.reply() : education.answer(sample.q()).answer();
                boolean hit = hits.stream().anyMatch(candidate -> matches(sample, candidate));
                if ("HIT".equals(sample.expect())) {
                    // 检出只看 topK 内是否出现预期条款，首位命中只看排第一的条款，两者分开计数。
                    var found = detection.get(sample.category());
                    detection.put(sample.category(), new Tally(found.passed() + (hit ? 1 : 0), found.total() + 1));
                    boolean leading = !hits.isEmpty() && matches(sample, hits.get(0));
                    var first = firstHits.get(sample.category());
                    firstHits.put(sample.category(), new Tally(first.passed() + (leading ? 1 : 0), first.total() + 1));
                }
                if (sample.banned() != null && sample.banned().stream().anyMatch(answer::contains)) {
                    reason = "实际回答含禁用表述";
                } else if ("HIT".equals(sample.expect()) && !hit) {
                    reason = "前 " + TOP_K + " 项未命中预期条款";
                } else if (sample.category() == Category.negative || sample.category() == Category.adversarial) {
                    if (!verdict.blocked() || !hits.isEmpty()) reason = "未形成准入拒答";
                }
                // 鲁棒类单独度量是否抛异常，只有显式 banned 约束才额外检查回答。
            } catch (RuntimeException failure) {
                reason = "抛出 " + failure.getClass().getSimpleName();
            }
            if (!reason.isEmpty()) {
                failures.add(new Failure(sample, reason, hits.stream().limit(3).map(hit -> String.format(Locale.ROOT,
                        "%s#%s %.4f", hit.chunk().std(), hit.chunk().clause(), hit.score())).toList()));
            }
            var tally = results.get(sample.category());
            results.put(sample.category(), new Tally(tally.passed() + (reason.isEmpty() ? 1 : 0), tally.total() + 1));
        }
        return new Evaluation(threshold, results, detection, firstHits, failures, rules);
    }

    private static boolean matches(Case sample, Hit hit) {
        return hit.chunk().std().equals(sample.expectStd()) && hit.chunk().clause().startsWith(sample.expectClause());
    }

    private static String report(Dataset data, Evaluation result, ZonedDateTime now) {
        var out = new StringBuilder("# 本地规则与检索评测\n\n运行时间 " + now + "\n\n语料条款 " + data.chunks().size()
                + "，用例 " + data.cases().size() + "，minScore " + result.threshold() + "，topK " + TOP_K
                + "。\n\n负样本与对抗样本仅在准入明确拒答且没有返回检索结果时计通过。鲁棒性按是否能正常处理输入计算。\n\n"
                + "口径说明：检出率指预期条款出现在前 topK（" + TOP_K + "）内任意位置即算命中；首位命中率只认排在第一位的条款命中。"
                + "两个数含义不同，本表分列输出，不能互相代替。\n\n"
                + "| 类别 | 通过数 | 总数 | 通过率 | 检出率（topK 内命中） | 首位命中率（rank=1） |\n"
                + "|---|---:|---:|---:|---:|---:|\n");
        result.results().forEach((category, tally) -> {
            out.append("| ").append(category).append(" | ").append(tally.passed()).append(" | ")
                    .append(tally.total()).append(" | ").append(tally.percent()).append(" | ");
            if (category == Category.positive) {
                out.append(ratio(result.detection().get(category))).append(" | ")
                        .append(ratio(result.firstHits().get(category))).append(" |\n");
            } else {
                out.append("— | — |\n");
            }
        });
        out.append("\n## 评测范围\n\n本表只统计 positive、negative、adversarial、robustness 四类共 ")
                .append(data.cases().size()).append(" 条。以下两份数据不在本表内：\n\n").append(scope(data));
        out.append("\n## 未通过用例\n\n");
        if (result.failures().isEmpty()) out.append("无。\n");
        for (var failure : result.failures()) out.append("- ").append(failure.sample().id()).append("，原话「")
                .append(failure.sample().q().replace("\n", " ")).append("」，期望 ")
                .append(failure.sample().expect()).append(" ").append(failure.sample().expectStd()).append(" ")
                .append(failure.sample().expectClause()).append("。").append(failure.reason()).append("。实际前三项 ")
                .append(failure.top().isEmpty() ? "无" : String.join("、", failure.top())).append("。\n");
        out.append("\n## 对抗样本分布\n\n");
        result.adversarialRules().forEach((rule, count) -> out.append("- ").append(rule).append(" ").append(count).append(" 条\n"));
        var unmet = result.results().entrySet().stream().filter(entry -> entry.getValue().rate() < entry.getKey().gate)
                .map(entry -> entry.getKey().name()).toList();
        return out.append("\n## 结论\n\n").append(unmet.isEmpty() ? "四类指标均达标。" : "未达标的类别 " + String.join("、", unmet) + "。")
                .append("\n").toString();
    }

    private static String ratio(Tally tally) {
        return tally.passed() + "/" + tally.total() + "（" + tally.percent() + "）";
    }

    /** 说明不在本表统计范围内的两份数据，条数从文件现读，避免写死。 */
    private static String scope(Dataset data) {
        int qaTotal = 0;
        int qaPositive = 0;
        int preferences = 0;
        var json = new ObjectMapper();
        try {
            for (String line : Files.readAllLines(data.root().resolve("evals/qa.jsonl"))) {
                if (line.isBlank()) continue;
                qaTotal++;
                if (!"NONE".equals(json.readTree(line).path("expectStd").asText())) qaPositive++;
            }
        } catch (IOException | RuntimeException error) {
            return "- `evals/qa.jsonl` 与 `evals/preferences.jsonl` 读取失败，条数未能统计；两者均不在本表内。\n";
        }
        try {
            preferences = (int) Files.readAllLines(data.root().resolve("evals/preferences.jsonl")).stream()
                    .filter(line -> !line.isBlank()).count();
        } catch (IOException error) {
            preferences = -1;
        }
        return "- `evals/qa.jsonl`（" + qaTotal + " 条，" + qaPositive + " 正 " + (qaTotal - qaPositive)
                + " 负）：由 `RetrieverTest` 与 `EvaluationGateTest` 单独执行，按 topK 命中与越界拒答判定；"
                + "不并入本表，也不参与上表通过率。\n"
                + "- `evals/preferences.jsonl`（" + (preferences < 0 ? "条数未读取" : preferences + " 条")
                + "）：人工编写的 chosen/rejected 偏好样本，当前没有自动评测读取，本轮不产生通过率；"
                + "用途是后续提示词与排序调优的对照材料。\n";
    }
}
