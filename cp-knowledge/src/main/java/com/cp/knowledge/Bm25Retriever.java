package com.cp.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class Bm25Retriever implements Retriever {
    private static final double K1 = 1.2;
    private static final double B = 0.75;
    private static final double EXACT_REFERENCE_BOOST = 2.0;
    private static final Pattern TOKEN_RUN = Pattern.compile("\\p{IsHan}+|[a-z0-9]+");
    private static final Pattern STANDARD_VERSION = Pattern.compile("-\\d{4}$");
    private static final int REFERENCE_FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private final List<Document> documents;
    private final Map<String, Integer> documentFrequency;
    private final double averageLength;
    private final double minScore;

    public Bm25Retriever(List<ClauseChunk> chunks) {
        this(chunks, RetrievalDefaults.configuredMinScore());
    }

    public Bm25Retriever(List<ClauseChunk> chunks, double minScore) {
        if (!Double.isFinite(minScore) || minScore < 0) {
            throw new IllegalArgumentException("检索阈值必须为非负有限数");
        }
        this.minScore = minScore;
        this.documents = chunks.stream().map(Bm25Retriever::index).toList();
        this.averageLength = documents.stream().mapToInt(Document::length).average().orElse(0);
        Map<String, Integer> frequency = new HashMap<>();
        documents.forEach(document -> document.terms().keySet()
                .forEach(term -> frequency.merge(term, 1, Integer::sum)));
        this.documentFrequency = Map.copyOf(frequency);
    }

    @Override
    public List<Hit> search(String query, int topK) {
        if (query == null || query.isBlank() || topK <= 0 || averageLength == 0) {
            return List.of();
        }
        Set<String> terms = termCounts(query).keySet();
        List<Hit> hits = new ArrayList<>();
        for (Document document : documents) {
            double score = score(document, terms);
            if (score > 0 && (document.standardReference().matcher(query).find()
                    || document.clauseReference().matcher(query).find())) {
                score *= EXACT_REFERENCE_BOOST;
            }
            if (score > 0 && score >= minScore) {
                hits.add(new Hit(document.chunk(), score));
            }
        }
        return hits.stream()
                .sorted(Comparator.comparingDouble(Hit::score).reversed().thenComparing(hit -> hit.chunk().id()))
                .limit(topK)
                .toList();
    }

    private double score(Document document, Set<String> terms) {
        double lengthNorm = K1 * (1 - B + B * document.length() / averageLength);
        double score = 0;
        for (String term : terms) {
            Integer tf = document.terms().get(term);
            if (tf != null) {
                int df = documentFrequency.get(term);
                double idf = Math.log1p((documents.size() - df + 0.5) / (df + 0.5));
                score += idf * tf * (K1 + 1) / (tf + lengthNorm);
            }
        }
        return score;
    }

    private static Document index(ClauseChunk chunk) {
        String section = chunk.section().equals(chunk.text()) ? "" : chunk.section();
        Map<String, Integer> terms = termCounts(String.join(" ", chunk.std(), chunk.clause(), section, chunk.text()));
        int length = terms.values().stream().mapToInt(Integer::intValue).sum();
        String standard = STANDARD_VERSION.matcher(chunk.std()).replaceFirst("");
        String standardReference = Pattern.quote(standard);
        if (!standard.equals(chunk.std())) {
            standardReference += "(?:" + Pattern.quote(chunk.std().substring(standard.length())) + ")?";
        }
        Pattern standardPattern = Pattern.compile("(?<![a-z0-9])" + standardReference + "(?![a-z0-9-]|\\.\\d)",
                REFERENCE_FLAGS);
        String clauseReference = Pattern.quote(chunk.clause());
        if (chunk.clause().matches("\\d+")) {
            clauseReference = "(?:条款\\s*" + clauseReference + "|" + clauseReference + "\\s*条)";
        }
        Pattern clausePattern = Pattern.compile("(?<![a-z0-9.])" + clauseReference + "(?![a-z0-9-]|\\.\\d)",
                REFERENCE_FLAGS);
        return new Document(chunk, terms, length, standardPattern, clausePattern);
    }

    private static Map<String, Integer> termCounts(String text) {
        Map<String, Integer> terms = new HashMap<>();
        var runs = TOKEN_RUN.matcher(text.toLowerCase(Locale.ROOT));
        while (runs.find()) {
            String run = runs.group();
            if (Character.UnicodeScript.of(run.codePointAt(0)) == Character.UnicodeScript.HAN) {
                int[] characters = run.codePoints().toArray();
                for (int index = 0; index + 1 < characters.length; index++) {
                    terms.merge(new String(characters, index, 2), 1, Integer::sum);
                }
            } else {
                terms.merge(run, 1, Integer::sum);
            }
        }
        return terms;
    }

    private record Document(ClauseChunk chunk, Map<String, Integer> terms, int length,
                            Pattern standardReference, Pattern clauseReference) {
    }
}
