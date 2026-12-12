package com.cp.agent.extract;

import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmException;
import com.cp.agent.llm.PromptResource;
import com.cp.agent.safety.SafetyGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Set;

public final class LlmSlotExtractor implements SlotExtractor {
    private static final Logger LOGGER = LoggerFactory.getLogger(LlmSlotExtractor.class);
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> DUST_TYPES = Set.of("SILICA", "COAL", "OTHER");
    private static final Set<String> INTENSITIES = Set.of("I", "II", "III", "IV");

    private final LlmClient client;
    private final RuleBasedExtractor rules;
    private final String prompt = PromptResource.load("extract-risk.md");

    public LlmSlotExtractor(LlmClient client, RuleBasedExtractor rules) {
        this.client = client;
        this.rules = rules;
    }

    @Override
    public RiskSlots extract(String userInput) {
        RiskSlots fallback = rules.extract(userInput);
        if (userInput == null || userInput.isBlank()) {
            return fallback;
        }
        try {
            String response = client.complete(prompt, userInput);
            SafetyGuard.requireSafeModelOutput(response);
            if (response == null || response.isBlank()) {
                throw new IllegalArgumentException("槽位响应为空");
            }
            JsonNode data = JSON.readTree(stripFences(response));
            // 允许模型附加额外字段，但五个槽位键必须齐全
            if (!data.isObject() || data.size() < 5 || !data.has("dustType") || !data.has("freeSilicaPercent")
                    || !data.has("measuredCtwa") || !data.has("laborIntensity") || !data.has("years")) {
                throw new IllegalArgumentException("槽位响应结构错误");
            }
            String dust = choice(data.get("dustType"), DUST_TYPES);
            String intensity = choice(data.get("laborIntensity"), INTENSITIES);
            Double silica = number(data.get("freeSilicaPercent"), 100);
            Double concentration = number(data.get("measuredCtwa"), Double.MAX_VALUE);
            Double years = number(data.get("years"), Double.MAX_VALUE);

            // 分级所需数值必须能在原话中由规则复核。
            requireGrounded(silica, fallback.freeSilicaPercent());
            requireGrounded(concentration, fallback.measuredCtwa());
            requireGrounded(years, fallback.years());
            return new RiskSlots(prefer(fallback.dustType(), dust), fallback.freeSilicaPercent(), fallback.measuredCtwa(),
                    prefer(fallback.laborIntensity(), intensity), fallback.years());
        } catch (LlmException | JsonProcessingException | IllegalArgumentException exception) {
            LOGGER.warn("模型槽位抽取失败，已回退规则抽取（{}）", exception.getClass().getSimpleName());
            return fallback;
        }
    }

    private static String choice(JsonNode field, Set<String> allowed) {
        if (field != null && field.isNull()) {
            return null;
        }
        if (field == null || !field.isTextual()) {
            throw new IllegalArgumentException("槽位枚举值无效");
        }
        // 模型可能返回小写枚举，统一大写后再校验
        String value = field.asText().toUpperCase(Locale.ROOT);
        if (!allowed.contains(value)) {
            throw new IllegalArgumentException("槽位枚举值无效");
        }
        return value;
    }

    private static Double number(JsonNode field, double max) {
        if (field != null && field.isNull()) {
            return null;
        }
        if (field == null) {
            throw new IllegalArgumentException("槽位数值类型无效");
        }
        // 模型可能把数值输出成字符串，这里统一解析
        double value;
        if (field.isNumber()) {
            value = field.doubleValue();
        } else if (field.isTextual()) {
            try {
                value = Double.parseDouble(field.asText().strip());
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("槽位数值类型无效");
            }
        } else {
            throw new IllegalArgumentException("槽位数值类型无效");
        }
        if (!Double.isFinite(value) || value < 0 || value > max) {
            throw new IllegalArgumentException("槽位数值超出范围");
        }
        return value;
    }

    /* 兼容模型用 ```json 围栏包裹输出的情况 */
    private static String stripFences(String response) {
        String text = response.strip();
        if (text.startsWith("```")) {
            int firstLine = text.indexOf('\n');
            text = firstLine >= 0 ? text.substring(firstLine + 1) : "";
            int closing = text.lastIndexOf("```");
            text = closing >= 0 ? text.substring(0, closing) : text;
        }
        return text.strip();
    }

    private static void requireGrounded(Double proposed, Double grounded) {
        if (proposed != null && !proposed.equals(grounded)) {
            throw new IllegalArgumentException("槽位数值无法从原话复核");
        }
    }

    private static <T> T prefer(T rule, T model) {
        return rule == null ? model : rule;
    }
}
