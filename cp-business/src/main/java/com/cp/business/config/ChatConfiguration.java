package com.cp.business.config;

import com.cp.agent.ChatOrchestrator;
import com.cp.agent.edu.EduAgent;
import com.cp.agent.material.MaterialAgent;
import com.cp.agent.training.TrainingAgent;
import com.cp.agent.selfcheck.SelfCheckAgent;
import com.cp.agent.extract.LlmSlotExtractor;
import com.cp.agent.extract.RuleBasedExtractor;
import com.cp.agent.extract.SlotExtractor;
import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmException;
import com.cp.agent.llm.LlmSettings;
import com.cp.agent.llm.OpenAiCompatibleClient;
import com.cp.agent.risk.RiskAgent;
import com.cp.agent.risk.RiskGradingService;
import com.cp.agent.risk.RiskParameters;
import com.cp.agent.router.Router;
import com.cp.agent.safety.SafetyGuard;
import com.cp.business.chat.SessionRateLimiter;
import com.cp.business.session.InMemorySessionStore;
import com.cp.business.session.SessionStore;
import com.cp.business.web.RequestMetrics;
import com.cp.knowledge.Bm25Retriever;
import com.cp.knowledge.ClauseChunk;
import com.cp.knowledge.IntakeGate;
import com.cp.knowledge.SafeRetriever;
import com.cp.knowledge.StandardsLoader;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

@Configuration(proxyBeanMethods = false)
public class ChatConfiguration {
    @Bean
    LlmSettings llmSettings(@Value("${cp.llm.base-url}") String address, @Value("${cp.llm.model}") String model,
                            @Value("${cp.llm.timeout-seconds}") int timeout) {
        String key = System.getenv("CP_LLM_API_KEY");
        return new LlmSettings(address.strip(), key == null ? "" : key.strip(), model.strip(), timeout);
    }

    public static boolean configured(LlmSettings settings) {
        return !settings.apiKey().isBlank() && !settings.baseUrl().isBlank() && !settings.model().isBlank();
    }

    @Bean
    LlmClient llmClient(LlmSettings settings) {
        if (!configured(settings)) {
            return (prompt, message) -> { throw new LlmException("模型未配置"); };
        }
        return RequestMetrics.observe(OpenAiCompatibleClient.observingUsage(settings, RequestMetrics::recordTokens));
    }

    @Bean
    StandardsLoader standardsLoader(@Value("${cp.knowledge.dir}") String directory) {
        return new StandardsLoader(DataPaths.resolveDirectory(directory));
    }

    @Bean
    KnowledgeCorpus knowledgeCorpus(StandardsLoader loader) {
        var chunks = loader.load();
        if (chunks.isEmpty()) {
            throw new IllegalStateException("知识库为空，请检查 cp.knowledge.dir 和 Markdown 条款文件。");
        }
        LoggerFactory.getLogger(ChatConfiguration.class).info("知识库加载完成，条款数={}", chunks.size());
        return new KnowledgeCorpus(chunks);
    }

    @Bean
    Bm25Retriever bm25Retriever(KnowledgeCorpus corpus) {
        return new Bm25Retriever(corpus.chunks());
    }

    @Bean
    IntakeGate intakeGate() {
        return new IntakeGate();
    }

    @Bean
    SafeRetriever safeRetriever(Bm25Retriever retriever, IntakeGate intake) {
        return new SafeRetriever(retriever, intake);
    }

    @Bean
    RiskGradingService riskGradingService(@Value("${cp.risk.params}") String path) throws IOException {
        return new RiskGradingService(RiskParameters.load(DataPaths.resolveFile(path)));
    }

    @Bean
    RiskAgent riskAgent(RiskGradingService grading, KnowledgeCorpus corpus) {
        return new RiskAgent(grading, corpus.chunks());
    }

    @Bean
    Router router(LlmSettings settings, LlmClient client) {
        return new Router(configured(settings) ? client : null);
    }

    @Bean
    SlotExtractor slotExtractor(LlmSettings settings, LlmClient client) {
        var rules = new RuleBasedExtractor();
        return configured(settings) ? new LlmSlotExtractor(client, rules) : rules;
    }

    @Bean
    SafetyGuard safetyGuard() {
        return new SafetyGuard();
    }

    @Bean
    EduAgent eduAgent(SafeRetriever retriever, LlmSettings settings, LlmClient client) {
        return new EduAgent(retriever, configured(settings) ? client : null);
    }

    @Bean
    SelfCheckAgent selfCheckAgent(@Value("${cp.selfcheck.path:}") String configured,
                                  @Value("${cp.risk.params}") String riskParams) throws IOException {
        Path config = configured.isBlank()
                ? DataPaths.resolveFile(riskParams).resolveSibling("selfcheck.json")
                : DataPaths.resolveFile(configured);
        return new SelfCheckAgent(config);
    }

    @Bean
    TrainingAgent trainingAgent(KnowledgeCorpus corpus, @Value("${cp.training.path:data/exam.json}") String path)
            throws IOException {
        return new TrainingAgent(DataPaths.resolveFile(path), corpus.chunks(), Clock.systemUTC());
    }

    @Bean
    MaterialAgent materialAgent(SafeRetriever retriever, LlmSettings settings, LlmClient client,
                                @Value("${cp.material.path:data/material-templates.json}") String path) throws IOException {
        return new MaterialAgent(DataPaths.resolveFile(path), retriever, configured(settings) ? client : null);
    }

    @Bean
    ChatOrchestrator chatOrchestrator(RiskAgent riskAgent, Router router, SlotExtractor extractor, IntakeGate intake,
                                      SafetyGuard safety, EduAgent edu, SelfCheckAgent selfcheck,
                                      TrainingAgent training, MaterialAgent material) {
        return new ChatOrchestrator(riskAgent, router, extractor, intake, safety, edu, selfcheck, training, material);
    }

    @Bean
    SessionStore sessionStore() {
        return new InMemorySessionStore(Clock.systemUTC());
    }

    @Bean
    SessionRateLimiter sessionRateLimiter() {
        return new SessionRateLimiter(Clock.systemUTC());
    }

    public record KnowledgeCorpus(List<ClauseChunk> chunks) {
    }
}
