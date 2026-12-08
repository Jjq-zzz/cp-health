package com.cp.agent;

import com.cp.agent.llm.LlmClient;

final class MockLlmClient implements LlmClient {
    private final String reply;
    private int calls;

    MockLlmClient(String reply) {
        this.reply = reply;
    }

    @Override
    public String complete(String systemPrompt, String userMessage) {
        calls++;
        return reply;
    }

    int calls() {
        return calls;
    }
}
