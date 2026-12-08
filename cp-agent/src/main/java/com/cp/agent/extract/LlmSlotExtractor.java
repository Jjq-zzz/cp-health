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
            JsonNode data = JSON.readTree(response);
            if (!data.isObject() || data.size() != 5) {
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
        if (field == null || !field.isTextual() || !allowed.contains(field.asText())) {
            throw new IllegalArgumentException("槽位枚举值无效");
        }
        return field.asText();
    }

    private static Double number(JsonNode field, double max) {
        if (field != null && field.isNull()) {
            return null;
        }
        if (field == null || !field.isNumber()) {
            throw new IllegalArgumentException("槽位数值类型无效");
        }
        double value = field.doubleValue();
        if (!Double.isFinite(value) || value < 0 || value > max) {
            throw new IllegalArgumentException("槽位数值超出范围");
        }
        return value;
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
