package com.cp.agent.llm;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 用自写的假传输替身测试客户端，不使用任何 mock 框架。
 *
 * <p>这样测试只依赖 JDK + JUnit，不会因为 mock 框架在特定 JDK 上的字节码增强限制而变红。
 */
class OpenAiCompatibleClientTest {

    @Test
    void blankBaseUrlIsUnconfigured() {
        assertThrows(IllegalStateException.class,
                () -> new OpenAiCompatibleClient(new LlmSettings("", "", "", 15)));
    }

    @Test
    void buildsChatCompletionsRequestAndReadsAssistantContent() {
        var transport = new FakeTransport();
        transport.enqueue(new HttpTransport.Reply(200,
                "{\"choices\":[{\"message\":{\"content\":\"结构化结果\"}}],\"usage\":{\"total_tokens\":15}}"));

        var client = new OpenAiCompatibleClient(settings(), transport);
        assertEquals("结构化结果", client.complete("系统消息", "用户输入"));

        assertEquals(List.of("https://example.invalid/v1/chat/completions"), transport.urls());
        assertEquals(Duration.ofSeconds(5), transport.timeouts().get(0));
        assertTrue(transport.bodies().get(0).contains("\"role\":\"system\""));
        assertTrue(transport.bodies().get(0).contains("用户输入"));
        assertTrue(transport.bodies().get(0).contains("\"model\":\"测试模型\""));
    }

    @Test
    void sendsBearerTokenOnlyWhenConfigured() {
        var withKey = new FakeTransport();
        withKey.enqueue(new HttpTransport.Reply(200, ok("结果")));
        new OpenAiCompatibleClient(
                new LlmSettings("https://example.invalid/v1/", "sk-test", "测试模型", 5), withKey)
                .complete("系统", "用户");
        assertEquals("sk-test", withKey.tokens().get(0));

        var withoutKey = new FakeTransport();
        withoutKey.enqueue(new HttpTransport.Reply(200, ok("结果")));
        new OpenAiCompatibleClient(
                new LlmSettings("https://example.invalid/v1/", "", "测试模型", 5), withoutKey)
                .complete("系统", "用户");
        assertTrue(withoutKey.tokens().get(0) == null || withoutKey.tokens().get(0).isBlank(),
                "未配置密钥时不应携带 Authorization（传输层靠 isBlank 判定）");
    }

    @Test
    void reportsHttpFailuresInvalidJsonAndMissingContent() {
        var transport = new FakeTransport();
        transport.enqueue(new HttpTransport.Reply(401, "{}"));
        transport.enqueue(new HttpTransport.Reply(200, "<html>"));
        transport.enqueue(new HttpTransport.Reply(200, "{\"choices\":[]}"));

        var client = new OpenAiCompatibleClient(settings(), transport);
        assertTrue(assertThrows(LlmException.class, () -> client.complete("系统", "用户"))
                .getMessage().contains("401"));
        assertThrows(LlmException.class, () -> client.complete("系统", "用户"));
        assertThrows(LlmException.class, () -> client.complete("系统", "用户"));
    }

    @Test
    void wrapsTimeoutAndInterruptionAsLlmException() {
        var transport = new FakeTransport();
        transport.failWith(new HttpTimeoutException("模拟超时"));
        assertThrows(LlmException.class,
                () -> new OpenAiCompatibleClient(settings(), transport).complete("系统", "用户"));

        var interrupted = new FakeTransport();
        interrupted.failWith(new InterruptedException("模拟中断"));
        assertThrows(LlmException.class,
                () -> new OpenAiCompatibleClient(settings(), interrupted).complete("系统", "用户"));
        // 中断标记不应被吞掉
        assertTrue(Thread.currentThread().isInterrupted());
        Thread.interrupted();
    }

    @Test
    void appendsChatCompletionsPathFromBareBaseUrl() {
        var transport = new FakeTransport();
        transport.enqueue(new HttpTransport.Reply(200, ok("结果")));
        new OpenAiCompatibleClient(
                new LlmSettings("https://api.example.invalid", "", "测试模型", 5), transport)
                .complete("系统", "用户");
        assertEquals("https://api.example.invalid/v1/chat/completions", transport.urls().get(0));
    }

    private static String ok(String content) {
        return "{\"choices\":[{\"message\":{\"content\":\"" + content + "\"}}]}";
    }

    private static LlmSettings settings() {
        return new LlmSettings("https://example.invalid/v1/", "", "测试模型", 5);
    }

    /** 记录调用并按队列返回预设结果或抛出预设异常。 */
    private static final class FakeTransport implements HttpTransport {
        private final Deque<Object> results = new ArrayDeque<>();
        private final List<String> urls = new ArrayList<>();
        private final List<String> bodies = new ArrayList<>();
        private final List<Duration> timeouts = new ArrayList<>();
        private final List<String> tokens = new ArrayList<>();

        void enqueue(HttpTransport.Reply reply) {
            results.add(reply);
        }

        void failWith(Exception exception) {
            results.add(exception);
        }

        @Override
        public Reply post(String url, String jsonBody, Duration timeout, String bearerToken)
                throws IOException, InterruptedException {
            urls.add(url);
            bodies.add(jsonBody);
            timeouts.add(timeout);
            tokens.add(bearerToken);
            Object next = results.isEmpty()
                    ? new HttpTransport.Reply(500, "{}")
                    : results.poll();
            if (next instanceof Exception exception) {
                if (exception instanceof IOException io) {
                    throw io;
                }
                if (exception instanceof InterruptedException interrupted) {
                    throw interrupted;
                }
                throw new IOException(exception);
            }
            return (HttpTransport.Reply) next;
        }

        List<String> urls() {
            return urls;
        }

        List<String> bodies() {
            return bodies;
        }

        List<Duration> timeouts() {
            return timeouts;
        }

        List<String> tokens() {
            return tokens;
        }
    }
}
