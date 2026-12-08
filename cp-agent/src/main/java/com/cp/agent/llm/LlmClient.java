package com.cp.agent.llm;

@FunctionalInterface
public interface LlmClient {
    String complete(String systemPrompt, String userMessage);
}
