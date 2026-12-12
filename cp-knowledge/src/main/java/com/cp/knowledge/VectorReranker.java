package com.cp.knowledge;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 在经过 BM25 阈值校验的候选条款上用稀疏字符向量重排，可离线运行。 */
public final class VectorReranker implements Retriever {
    private static final double VECTOR_WEIGHT = 0.20;
    private final Retriever lexical;
    private final Map<String, Vector> vectors = new HashMap<>();

    public VectorReranker(Retriever lexical, List<ClauseChunk> chunks) {
        this.lexical = lexical;
        for (ClauseChunk chunk : chunks) {
            vectors.put(chunk.id(), vector(chunk.section() + " " + chunk.text()));
        }
    }

    @Override
    public List<Hit> search(String query, int topK) {
        var candidates = lexical.search(query, topK);
        if (candidates.size() < 2) return candidates;
        var input = vector(query);
        if (input.norm() == 0) return candidates;
        double maximum = candidates.get(0).score();
        return candidates.stream().sorted(Comparator.comparingDouble((Hit hit) ->
                (1 - VECTOR_WEIGHT) * hit.score() / maximum
                        + VECTOR_WEIGHT * cosine(input, vectors.get(hit.chunk().id()))).reversed()).toList();
    }

    private static double cosine(Vector query, Vector document) {
        if (document == null || document.norm() == 0) return 0;
        double dot = query.weights().entrySet().stream()
                .mapToDouble(entry -> entry.getValue() * document.weights().getOrDefault(entry.getKey(), 0.0)).sum();
        return dot / (query.norm() * document.norm());
    }

    private static Vector vector(String text) {
        var normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var weights = new HashMap<String, Double>();
        int previous = -1;
        for (int point : normalized.codePoints().toArray()) {
            if (!Character.isLetterOrDigit(point)) {
                previous = -1;
                continue;
            }
            weights.merge(Character.toString(point), 1.0, Double::sum);
            if (previous >= 0) {
                weights.merge(Character.toString(previous) + Character.toString(point), 2.0, Double::sum);
            }
            previous = point;
        }
        weights.replaceAll((term, count) -> Math.log1p(count));
        double norm = Math.sqrt(weights.values().stream().mapToDouble(value -> value * value).sum());
        return new Vector(weights, norm);
    }

    private record Vector(Map<String, Double> weights, double norm) {
    }
}
