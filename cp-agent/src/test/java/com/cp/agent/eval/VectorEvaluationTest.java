package com.cp.agent.eval;

import com.cp.knowledge.Bm25Retriever;
import com.cp.knowledge.RetrievalDefaults;
import com.cp.knowledge.SafeRetriever;
import com.cp.knowledge.VectorReranker;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VectorEvaluationTest {
    @Test
    void comparesOptionalRerankingWithTheExistingEvidenceAndSafetyGates() throws IOException {
        var data = EvalRunner.load();
        double threshold = RetrievalDefaults.configuredMinScore();
        var lexical = new Bm25Retriever(data.chunks(), threshold);
        var baseline = new SafeRetriever(lexical);
        var reranked = new SafeRetriever(new VectorReranker(lexical, data.chunks()));
        var before = EvalRunner.evaluate(data, threshold, baseline);
        var after = EvalRunner.evaluate(data, threshold, reranked);
        assertEquals(before.results(), after.results(), "重排不能降低各类评测通过数");
        long total = data.cases().stream().filter(sample -> sample.category() == EvalRunner.Category.positive).count();
        System.out.printf("向量重排对比：首位命中 BM25 %d/%d，重排 %d/%d；四类验收通过数相同。%n",
                firstHits(data, baseline), total, firstHits(data, reranked), total);
    }

    private static long firstHits(EvalRunner.Dataset data, SafeRetriever retrieval) {
        return data.cases().stream().filter(sample -> sample.category() == EvalRunner.Category.positive)
                .filter(sample -> retrieval.search(sample.q(), EvalRunner.TOP_K).stream().findFirst()
                        .filter(hit -> hit.chunk().std().equals(sample.expectStd())
                                && hit.chunk().clause().startsWith(sample.expectClause())).isPresent())
                .count();
    }
}
