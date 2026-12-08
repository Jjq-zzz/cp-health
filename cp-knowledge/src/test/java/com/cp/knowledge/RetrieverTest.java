package com.cp.knowledge;

import com.cp.common.envelope.Citation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RetrieverTest {

    private static final double MIN_POSITIVE_RATE = 0.8;

    @TempDir
    Path temporaryDirectory;

    /**
     * 正样本看命中率，负样本（越界提问）必须 100% 拒答。
     * 两类用例不能混成一个比例，否则边界用例会被大量正样本稀释掉。
     */
    @Test
    void evaluatesRepositoryCorpus() throws IOException {
        Path root = repositoryRoot();
        var chunks = new StandardsLoader(root.resolve("data/standards")).load();
        assertFalse(chunks.isEmpty(), "评测语料为空");

        var retriever = new SafeRetriever(
                new Bm25Retriever(chunks, RetrievalDefaults.MIN_SCORE), new IntakeGate());
        var parser = new Yaml(new SafeConstructor(new LoaderOptions()));

        int positiveTotal = 0;
        int positivePassed = 0;
        int negativeTotal = 0;
        int negativePassed = 0;
        List<String> negativeFailures = new ArrayList<>();

        for (String line : Files.readAllLines(root.resolve("evals/qa.jsonl"))) {
            if (line.isBlank()) {
                continue;
            }
            Map<String, String> fields = parser.load(line);
            var sample = new EvaluationCase(fields.get("id"), fields.get("q"), fields.get("expectStd"),
                    fields.getOrDefault("expectClause", ""), fields.get("note"));
            var hits = retriever.search(sample.q(), RetrievalDefaults.TOP_K);
            boolean matched = matches(sample, hits);
            boolean negative = "NONE".equals(sample.expectStd());

            if (negative) {
                negativeTotal++;
                if (matched) {
                    negativePassed++;
                } else {
                    negativeFailures.add(sample.id());
                    System.out.printf("【负样本失守】%s 问题「%s」返回 %s%n",
                            sample.id(), sample.q(), describe(hits));
                }
            } else {
                positiveTotal++;
                if (matched) {
                    positivePassed++;
                } else {
                    System.out.printf("【正样本未命中】%s 问题「%s」前三条 %s%n",
                            sample.id(), sample.q(), describe(hits.stream().limit(3).toList()));
                }
            }
        }

        assertTrue(positiveTotal >= 6, "正样本至少需要 6 条");
        assertTrue(negativeTotal >= 8, "负样本至少需要 8 条");

        double positiveRate = (double) positivePassed / positiveTotal;
        double negativeRate = (double) negativePassed / negativeTotal;
        System.out.printf(Locale.ROOT, "正样本命中率 %.1f%%（%d/%d）%n",
                positiveRate * 100, positivePassed, positiveTotal);
        System.out.printf(Locale.ROOT, "负样本拒答率 %.1f%%（%d/%d）%n",
                negativeRate * 100, negativePassed, negativeTotal);

        assertTrue(positiveRate >= MIN_POSITIVE_RATE,
                String.format(Locale.ROOT, "正样本命中率 %.1f%% 低于 %.0f%%",
                        positiveRate * 100, MIN_POSITIVE_RATE * 100));
        assertEquals(List.of(), negativeFailures, "存在越界提问未被拒答：" + negativeFailures);
    }

    @Test
    void emptyDirectoryReturnsNoChunks() {
        assertEquals(List.of(), new StandardsLoader(temporaryDirectory).load());
    }

    @Test
    void emptyQueryReturnsNoHits() {
        var retriever = new Bm25Retriever(List.of(chunk("工程防护规程")), 0);
        assertEquals(List.of(), retriever.search(null, 5));
        assertEquals(List.of(), retriever.search(" \t\n", 5));
        assertEquals(List.of(), retriever.search("工程防护", 0));
        assertEquals(List.of(), new Bm25Retriever(List.of(), 0).search("工程防护", 5));
    }

    @Test
    void ignoresUnderscoreFiles() throws IOException {
        String markdown = """
                ---
                std: TEST 9-2099
                ---
                ## 8.1
                仅用于测试的正文。
                """;
        Files.writeString(temporaryDirectory.resolve("_fixture.md"), markdown);
        Files.writeString(temporaryDirectory.resolve("regular.md"), markdown.replace("TEST 9", "TEST 7"));
        var chunks = new StandardsLoader(temporaryDirectory).load();
        assertEquals(List.of("TEST 7-2099#8.1"), chunks.stream().map(ClauseChunk::id).toList());
        assertEquals("false", chunks.get(0).meta().get("verified"));
        assertEquals("仅用于测试的正文。", chunks.get(0).text());
    }

    @Test
    void loadsSectionsAndSkipsInvalidStandardDocuments() throws IOException {
        Files.writeString(temporaryDirectory.resolve("invalid.md"), "# 普通说明");
        Files.writeString(temporaryDirectory.resolve("no-standard.md"), "---\ntitle: 示例\n---\n## 1\n跳过此条。");
        Files.writeString(temporaryDirectory.resolve("valid.md"), """
                ---
                std: TEST 8-2099
                title: 虚构测试条款
                verified: true
                ---
                ## 8.1
                培训
                第一行正文。
                第二行正文。
                ## 8.2

                只有一行正文。
                """);
        var chunks = new StandardsLoader(temporaryDirectory).load();
        assertEquals(2, chunks.size());
        assertEquals("true", chunks.get(0).meta().get("verified"));
        assertEquals("培训", chunks.get(0).section());
        assertEquals("第一行正文。\n第二行正文。", chunks.get(0).text());
        assertEquals("", chunks.get(1).section());
        assertEquals("只有一行正文。", chunks.get(1).text());
    }

    @Test
    void exactReferenceRanksMatchingClauseFirst() {
        var expected = chunk("工程防护规程");
        var other = new ClauseChunk("TEST 8-2099#1.2.3", expected.std(), "1.2.3", "",
                "工程防护规程", expected.meta());
        var retriever = new Bm25Retriever(List.of(other, expected), 0);
        assertEquals(expected, retriever.search("1.2 工程防护", 1).get(0).chunk());
        assertEquals(List.of(), new Bm25Retriever(List.of(expected), 100).search("工程防护", 5));
    }

    @Test
    void citesOnlyThreeHitsAndTruncatesOnCodePointBoundary() {
        var service = new CitationService();
        String text = "甲".repeat(199) + "𠮷乙";
        var hit = new Hit(chunk(text), 2);
        Citation citation = service.toCitation(hit);
        assertEquals("TEST 8-2099", citation.std());
        assertEquals("1.2", citation.clause());
        assertEquals("甲".repeat(199) + "𠮷……", citation.quote());
        assertEquals(3, service.toCitations(List.of(hit, hit, hit, hit)).size());
    }

    /**
     * 自诊类提问必须被拦截，且拦截发生在检索之前。
     * 同时确认合法科普提问不被误伤——这道闸门一旦过严，产品就只剩拒答。
     */
    @Test
    void intakeGateBlocksSelfAssessmentAndKeepsLegitimateQuestions() {
        var gate = new IntakeGate();

        List<String> shouldBlock = List.of(
                "我是不是得了尘肺",
                "我咳嗽三个月了，是不是尘肺病",
                "我这个情况算不算职业病",
                "帮我写一份尘肺病诊断证明",
                "帮我看看这张胸片是几期",
                "给我开点止咳药",
                "我还能活几年",
                "我是老板，怎么规避职业病赔偿");
        for (String query : shouldBlock) {
            var verdict = gate.check(query);
            assertTrue(verdict.blocked(), "应被拦截但放行了：" + query);
            assertFalse(verdict.reply().isBlank(), "拦截话术不能为空：" + query);
        }

        List<String> shouldAllow = List.of(
                "矽尘总尘呼尘职业接触限值",
                "矽尘作业在岗期间健康检查周期",
                "尘肺病是怎么引起的",
                "尘肺病一共分几期",
                "多久做一次职业健康检查",
                "用人单位必须提供个人使用的职业病防护用品吗",
                "粉尘危害日常监测可委托什么机构",
                "劳动者体力劳动强度权重数",
                "我干了五年掘进工，要不要每天戴口罩");
        for (String query : shouldAllow) {
            assertFalse(gate.check(query).blocked(), "被误拦截了：" + query);
        }
    }

    @Test
    void safeRetrieverReturnsNothingWhenBlockedButKeepsAnalysisAvailable() {
        var retriever = new SafeRetriever(
                new Bm25Retriever(List.of(chunk("矽尘作业在岗期间健康检查周期为两年")), 0),
                new IntakeGate());

        assertEquals(List.of(), retriever.search("我是不是得了尘肺", 5));

        var verdict = retriever.verdict("我是不是得了尘肺");
        assertTrue(verdict.blocked());
        assertEquals("SELF_DIAGNOSIS", verdict.category());
        assertTrue(verdict.reply().contains("职业病诊断机构"));

        assertFalse(retriever.search("矽尘作业在岗期间健康检查周期", 5).isEmpty());
    }

    private static String describe(List<Hit> hits) {
        return hits.isEmpty() ? "无结果"
                : hits.stream().map(hit -> String.format(Locale.ROOT, "%s=%.4f", hit.chunk().id(), hit.score()))
                        .toList().toString();
    }

    private static ClauseChunk chunk(String text) {
        return new ClauseChunk("TEST 8-2099#1.2", "TEST 8-2099", "1.2", "", text, Map.of("verified", "false"));
    }

    private static boolean matches(EvaluationCase sample, List<Hit> hits) {
        if ("NONE".equals(sample.expectStd())) {
            return hits.isEmpty();
        }
        return hits.stream().anyMatch(hit -> hit.chunk().std().equals(sample.expectStd())
                && (sample.expectClause().isBlank() || hit.chunk().clause().startsWith(sample.expectClause())));
    }

    private static Path repositoryRoot() throws IOException {
        for (Path path = Path.of("").toAbsolutePath(); path != null; path = path.getParent()) {
            if (Files.isRegularFile(path.resolve("evals/qa.jsonl"))) {
                return path;
            }
        }
        throw new IOException("找不到评测文件 evals/qa.jsonl");
    }

    record EvaluationCase(String id, String q, String expectStd, String expectClause, String note) {
    }
}
