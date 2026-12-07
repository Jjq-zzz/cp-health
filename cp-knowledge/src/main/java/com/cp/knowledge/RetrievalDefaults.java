package com.cp.knowledge;

public final class RetrievalDefaults {
    public static final double MIN_SCORE = 1.5;
    public static final int TOP_K = 5;
    public static final String MIN_SCORE_PROPERTY = "cp.retrieval.min-score";

    private RetrievalDefaults() {
    }

    public static double configuredMinScore() {
        String value = System.getProperty(MIN_SCORE_PROPERTY);
        return value == null ? MIN_SCORE : Double.parseDouble(value);
    }
}
