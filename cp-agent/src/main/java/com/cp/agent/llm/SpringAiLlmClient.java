package com.cp.agent.llm;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.util.function.LongConsumer;

public final class SpringAiLlmClient implements LlmClient {
    private final ChatClient client;
    private final LongConsumer usageObserver;

    public SpringAiLlmClient(LlmSettings settings, LongConsumer usageObserver) {
        URI endpoint = OpenAiCompatibleClient.endpoint(settings.baseUrl());
        var http = new SimpleClientHttpRequestFactory();
        var timeout = Duration.ofSeconds(settings.timeoutSeconds());
        http.setConnectTimeout(timeout);
        http.setReadTimeout(timeout);

        var api = OpenAiApi.builder().baseUrl(endpoint.getScheme() + "://" + endpoint.getRawAuthority())
                .completionsPath(endpoint.getRawPath()).apiKey(settings.apiKey())
                .restClientBuilder(RestClient.builder().requestFactory(http)).build();
        var model = OpenAiChatModel.builder().openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model(settings.model()).build())
                .retryTemplate(RetryTemplate.builder().maxAttempts(1).build()).build();
        this.client = ChatClient.create(model);
        this.usageObserver = usageObserver;
    }

    @Override
    public String complete(String systemPrompt, String userMessage) {
        ChatResponse response;
        try {
            response = client.prompt(new Prompt(new SystemMessage(systemPrompt), new UserMessage(userMessage)))
                    .call().chatResponse();
        } catch (RuntimeException exception) {
            throw new LlmException("Spring AI 模型调用失败（" + exception.getClass().getSimpleName() + "）");
        }
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new LlmException("Spring AI 模型响应缺少正文");
        }
        var tokens = response.getMetadata().getUsage().getTotalTokens();
        if (tokens != null && tokens >= 0) usageObserver.accept(tokens);
        String content = response.getResult().getOutput().getText();
        if (content == null || content.isBlank()) throw new LlmException("Spring AI 模型返回空文本");
        return content;
    }
}
