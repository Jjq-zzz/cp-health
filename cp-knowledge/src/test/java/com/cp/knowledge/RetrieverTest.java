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
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RetrieverTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void evaluatesRepositoryCorpus() throws IOException {
        Path root = repositoryRoot();
        var chunks = new StandardsLoader(root.resolve("data/standards")).load();
        assertFalse(chunks.isEmpty(), "评测语料为空");
        var retriever = new Bm25Retriever(chunks, RetrievalDefaults.MIN_SCORE);
        var parser = new Yaml(new SafeConstructor(new LoaderOptions()));
        int total = 0;
        int passed = 0;
        for (String line : Files.readAllLines(root.resolve("evals/qa.jsonl"))) {
            if (line.isBlank()) {
                continue;
            }
            Map<String, String> fields = parser.load(line);
            var sample = new EvaluationCase(fields.get("id"), fields.get("q"), fields.get("expectStd"),
                    fields.getOrDefault("expectClause", ""), fields.get("note"));
            var hits = retriever.search(sample.q(), RetrievalDefaults.TOP_K);
            boolean matched = matches(sample, hits);
            if (matched) {
                passed++;
            } else {
                var topThree = hits.stream().limit(3)
                        .map(hit -> String.format(Locale.ROOT, "%s=%.4f", hit.chunk().id(), hit.score()))
                        .toList();
                System.out.printf("未通过 %s，问题「%s」，前三条 %s%n", sample.id(), sample.q(), topThree);
            }
            total++;
            String topScore = hits.isEmpty() ? "无结果" : String.format(Locale.ROOT, "%.4f", hits.get(0).score());
            System.out.printf("%s | %s | %s%n", sample.id(), matched ? "通过" : "失败", topScore);
        }
        assertTrue(total >= 10, "评测至少需要 10 条用例");
        double rate = (double) passed / total;
        System.out.printf(Locale.ROOT, "检索命中率 %.1f%%（%d/%d）%n", rate * 100, passed, total);
        assertTrue(rate >= 0.7, "检索命中率低于 70%");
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
