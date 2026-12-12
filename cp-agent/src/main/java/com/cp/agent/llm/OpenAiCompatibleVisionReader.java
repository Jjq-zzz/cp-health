package com.cp.agent.llm;

import com.cp.agent.compliance.ComplianceVisionReader;
import com.cp.agent.compliance.VisionUnavailableException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** 用 OpenAI 兼容的多模态消息把照片转成现场描述，不依赖厂商 SDK。 */
public final class OpenAiCompatibleVisionReader implements ComplianceVisionReader {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int MAX_DESCRIPTION = 800;

    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final HttpTransport transport;
    private final String prompt;

    public OpenAiCompatibleVisionReader(LlmSettings settings) {
        this(settings, null);
    }

    OpenAiCompatibleVisionReader(LlmSettings settings, HttpTransport transport) {
        this.endpoint = OpenAiCompatibleClient.endpoint(settings.baseUrl());
        this.model = settings.model();
        this.apiKey = settings.apiKey();
        this.timeout = Duration.ofSeconds(settings.timeoutSeconds());
        this.transport = transport == null ? new JdkHttpTransport(timeout) : transport;
        this.prompt = PromptResource.load("compliance-vision.md");
    }

    @Override
    public String describe(String mediaType, byte[] image, String note) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new VisionUnavailableException("视觉模型未配置");
        }
        try {
            String text = "请描述这张现场照片里与粉尘防护有关的内容。"
                    + (note == null || note.isBlank() ? "" : "\n拍摄人补充：" + note);
            String dataUrl = "data:" + mediaType + ";base64," + Base64.getEncoder().encodeToString(image);
            String payload = JSON.writeValueAsString(Map.of(
                    "model", model,
                    "messages", List.of(
                            Map.of("role", "system", "content", prompt),
                            Map.of("role", "user", "content", List.of(
                                    Map.of("type", "text", "text", text),
                                    Map.of("type", "image_url", "image_url", Map.of("url", dataUrl)))))));
            HttpTransport.Reply reply = transport.post(endpoint.toString(), payload, timeout, apiKey);
            if (reply.status() < 200 || reply.status() >= 300) {
                throw new LlmException("视觉模型请求失败，HTTP 状态码 " + reply.status());
            }
            var body = JSON.readTree(reply.body());
            var content = body == null ? null : body.path("choices").path(0).path("message").path("content");
            if (content == null || !content.isTextual() || content.asText().isBlank()) {
                throw new LlmException("视觉模型响应缺少文本内容");
            }
            String description = content.asText().strip();
            return description.length() > MAX_DESCRIPTION ? description.substring(0, MAX_DESCRIPTION) : description;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmException("视觉模型请求被中断", exception);
        } catch (IOException exception) {
            throw new LlmException("视觉模型通信失败或响应 JSON 无效", exception);
        }
    }
}
