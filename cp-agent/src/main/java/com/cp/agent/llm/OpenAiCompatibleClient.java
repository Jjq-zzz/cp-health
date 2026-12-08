package com.cp.agent.llm;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/**
 * OpenAI 兼容的对话补全客户端（/chat/completions）。
 *
 * <p>不依赖任何厂商 SDK：只要目标服务实现 OpenAI 的 chat/completions 协议，
 * 改 base-url 与 model 即可切换（DeepSeek、通义、Kimi 等均兼容）。
 */
public final class OpenAiCompatibleClient implements LlmClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenAiCompatibleClient.class);
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final HttpTransport transport;
    private final LongConsumer usageObserver;

    public OpenAiCompatibleClient(LlmSettings settings) {
        this(settings, null);
    }

    OpenAiCompatibleClient(LlmSettings settings, HttpTransport transport) {
        this(settings, transport, ignored -> {});
    }

    public static OpenAiCompatibleClient observingUsage(LlmSettings settings, LongConsumer observer) {
        return new OpenAiCompatibleClient(settings, null, observer);
    }

    private OpenAiCompatibleClient(LlmSettings settings, HttpTransport transport, LongConsumer observer) {
        this.usageObserver = observer;
        this.endpoint = endpoint(settings.baseUrl());
        if (settings.model() == null || settings.model().isBlank() || settings.timeoutSeconds() <= 0) {
            throw new IllegalArgumentException("模型名称和正数超时秒数必须配置");
        }
        this.model = settings.model();
        this.apiKey = settings.apiKey();
        this.timeout = Duration.ofSeconds(settings.timeoutSeconds());
        this.transport = transport == null ? new JdkHttpTransport(timeout) : transport;
    }

    @Override
    public String complete(String systemPrompt, String userMessage) {
        long start = System.nanoTime();
        String tokenUsage = "未提供";
        try {
            String payload = JSON.writeValueAsString(Map.of(
                    "model", model, "messages", List.of(
                            Map.of("role", "system", "content", systemPrompt),
                            Map.of("role", "user", "content", userMessage))));

            HttpTransport.Reply reply = transport.post(endpoint.toString(), payload, timeout, apiKey);
            if (reply.status() < 200 || reply.status() >= 300) {
                throw new LlmException("模型请求失败，HTTP 状态码 " + reply.status());
            }
            var body = JSON.readTree(reply.body());
            if (body == null || !body.isObject()) {
                throw new LlmException("模型响应必须是 JSON 对象");
            }
            var tokens = body.path("usage").path("total_tokens");
            if (tokens.isIntegralNumber()) {
                tokenUsage = tokens.asText();
                if (tokens.canConvertToLong() && tokens.asLong() >= 0) {
                    usageObserver.accept(tokens.asLong());
                }
            }
            var content = body.path("choices").path(0).path("message").path("content");
            if (!content.isTextual() || content.asText().isBlank()) {
                throw new LlmException("模型响应缺少文本内容");
            }
            return content.asText();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmException("模型请求被中断", exception);
        } catch (IOException exception) {
            throw new LlmException("模型通信失败、超时或响应 JSON 无效", exception);
        } finally {
            LOGGER.info("模型请求耗时 {} 毫秒，令牌用量 {}",
                    Duration.ofNanos(System.nanoTime() - start).toMillis(), tokenUsage);
        }
    }

    private static URI endpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("模型地址未配置");
        }
        URI base = URI.create(baseUrl.strip());
        if (!("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
                || base.getHost() == null || base.getRawUserInfo() != null
                || base.getRawQuery() != null || base.getRawFragment() != null) {
            throw new IllegalArgumentException("模型地址必须是不带凭据、查询参数和片段的 HTTP 地址");
        }
        String address = base.toString().replaceFirst("/+$", "");
        if (address.endsWith("/chat/completions")) {
            return URI.create(address);
        }
        return URI.create(address + (base.getPath().replaceFirst("/+$", "").isEmpty() ? "/v1" : "")
                + "/chat/completions");
    }

    /** 便于诊断时打印，不输出密钥。 */
    @Override
    public String toString() {
        return "OpenAiCompatibleClient[model=" + model + ", endpoint=" + endpoint
                + ", keyConfigured=" + (apiKey != null && !apiKey.isBlank()) + "]";
    }
}
