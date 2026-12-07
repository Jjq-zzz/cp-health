package com.cp.knowledge;

import java.util.List;

public interface Retriever {
    List<Hit> search(String query, int topK);
}
