import com.cp.agent.extract.LlmSlotExtractor;
import com.cp.agent.extract.RuleBasedExtractor;
import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmException;
import com.cp.agent.llm.LlmSettings;
import com.cp.agent.llm.OpenAiCompatibleClient;
import com.cp.agent.llm.SpringAiLlmClient;
import com.cp.agent.safety.SafetyGuard;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

final class LiveLlmProbe {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        // 只读取运行环境中的凭据。日志输出由调用方丢弃。
        var settings = LlmSettings.load();
        LlmClient client = switch (System.getenv().getOrDefault("CP_LLM_ADAPTER", "spring-ai")) {
            case "spring-ai" -> new SpringAiLlmClient(settings, tokens -> {});
            case "compatible" -> new OpenAiCompatibleClient(settings);
            default -> throw new IllegalArgumentException("未知模型适配器");
        };
        var response = new AtomicReference<String>();
        var failure = new AtomicReference<String>();
        var extractor = new LlmSlotExtractor((system, input) -> {
            try {
                String raw = client.complete(system, input);
                response.set(raw);
                return raw;
            } catch (LlmException exception) {
                failure.set(exception.getClass().getSimpleName());
                throw exception;
            }
        }, new RuleBasedExtractor());
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) {
                response.set(null);
                failure.set(null);
                var slots = extractor.extract(json.readValue(line, String.class));
                var result = json.createObjectNode();
                result.set("slots", json.valueToTree(slots));
                result.put("responded", response.get() != null);
                result.put("error", failure.get());
                if (response.get() != null) {
                    try {
                        SafetyGuard.requireSafeModelOutput(response.get());
                        result.set("model", json.readTree(response.get()));
                    } catch (IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException exception) {
                        result.put("error", "模型输出未通过结构或安全检查");
                    }
                }
                System.out.println("CP_PROBE " + json.writeValueAsString(result));
            }
        }
    }
}
