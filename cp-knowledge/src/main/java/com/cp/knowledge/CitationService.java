package com.cp.knowledge;

import com.cp.common.envelope.Citation;

import java.util.List;

public final class CitationService {
    private static final int MAX_QUOTE_LENGTH = 200;
    private static final int MAX_CITATIONS = 3;

    public Citation toCitation(Hit hit) {
        ClauseChunk chunk = hit.chunk();
        String text = chunk.text();
        String quote = text.codePointCount(0, text.length()) > MAX_QUOTE_LENGTH
                ? text.substring(0, text.offsetByCodePoints(0, MAX_QUOTE_LENGTH)) + "……"
                : text;
        return new Citation(chunk.std(), chunk.clause(), quote);
    }

    public List<Citation> toCitations(List<Hit> hits) {
        return hits.stream().limit(MAX_CITATIONS).map(this::toCitation).toList();
    }
}
