package com.cp.business.web;

import com.cp.agent.llm.LlmSettings;
import com.cp.business.config.ChatConfiguration;
import com.cp.business.config.ChatConfiguration.KnowledgeCorpus;
import com.cp.business.session.SessionStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class HealthController {
    private final LlmSettings settings;
    private final KnowledgeCorpus corpus;
    private final SessionStore sessions;

    public HealthController(LlmSettings settings, KnowledgeCorpus corpus, SessionStore sessions) {
        this.settings = settings;
        this.corpus = corpus;
        this.sessions = sessions;
    }

    @GetMapping("/api/health")
    public Health health() {
        return new Health("UP", ChatConfiguration.configured(settings), corpus.chunks().size(), sessions.count());
    }

    public record Health(String status, boolean llmConfigured, int knowledgeChunks, int sessions) {
    }
}
