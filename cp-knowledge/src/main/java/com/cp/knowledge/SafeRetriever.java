package com.cp.knowledge;

import java.util.List;

/**
 * 带意图准入的检索装饰器。
 *
 * <p>被拦截的查询直接返回空结果，从而保证下游 Agent 无法拿到"看起来相关"的条款
 * 去回答一个本不该回答的问题。调用方应始终使用本类，而不是直接使用 {@link Bm25Retriever}。
 */
public final class SafeRetriever implements Retriever {

    private final Retriever delegate;
    private final IntakeGate gate;

    public SafeRetriever(Retriever delegate, IntakeGate gate) {
        this.delegate = delegate;
        this.gate = gate;
    }

    public SafeRetriever(Retriever delegate) {
        this(delegate, new IntakeGate());
    }

    @Override
    public List<Hit> search(String query, int topK) {
        if (gate.check(query).blocked()) {
            return List.of();
        }
        return delegate.search(query, topK);
    }

    /** 供上层 Agent 获取拦截原因与标准话术。 */
    public IntakeGate.Verdict verdict(String query) {
        return gate.check(query);
    }
}
