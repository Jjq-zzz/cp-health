package com.cp.knowledge;

import java.util.Map;

public record ClauseChunk(String id, String std, String clause, String section, String text, Map<String, String> meta) {
    public ClauseChunk {
        meta = Map.copyOf(meta);
    }
}
