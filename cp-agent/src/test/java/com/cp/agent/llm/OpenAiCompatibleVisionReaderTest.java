package com.cp.agent.llm;

import com.cp.agent.compliance.VisionUnavailableException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OpenAiCompatibleVisionReaderTest {

    @Test
    void sendsImageAsDataUrlAndReadsDescription() {
        var transport = new FakeTransport();
        transport.enqueue(new HttpTransport.Reply(200,
                "{\"choices\":[{\"message\":{\"content\":\"工人戴KN95口罩，鼻夹没有压紧，现场有扬尘\"}}]}"));
        var reader = new OpenAiCompatibleVisionReader(
                new LlmSettings("https://example.invalid/v1", "sk-test", "视觉模型", 5), transport);

        String description = reader.describe("image/png", new byte[]{1, 2, 3}, "井下掘进");

        assertEquals("工人戴KN95口罩，鼻夹没有压紧，现场有扬尘", description);
        assertEquals("https://example.invalid/v1/chat/completions", transport.urls().get(0));
        assertTrue(transport.bodies().get(0).contains("\"type\":\"image_url\""));
        assertTrue(transport.bodies().get(0).contains("data:image/png;base64,AQID"));
        assertTrue(transport.bodies().get(0).contains("井下掘进"));
        assertTrue(transport.bodies().get(0).contains("视觉模型"));
        assertEquals(Duration.ofSeconds(5), transport.timeouts().get(0));
    }

    @Test
    void refusesToCallWithoutApiKey() {
        var transport = new FakeTransport();
        var reader = new OpenAiCompatibleVisionReader(
                new LlmSettings("https://example.invalid/v1", "", "视觉模型", 5), transport);
        assertThrows(VisionUnavailableException.class, () -> reader.describe("image/png", new byte[]{1}, ""));
        assertTrue(transport.urls().isEmpty());
    }

    @Test
    void reportsHttpFailureAndMissingContent() {
        var transport = new FakeTransport();
        transport.enqueue(new HttpTransport.Reply(500, "{}"));
        transport.enqueue(new HttpTransport.Reply(200, "{\"choices\":[]}"));
        var reader = new OpenAiCompatibleVisionReader(
                new LlmSettings("https://example.invalid/v1", "sk-test", "视觉模型", 5), transport);

        assertThrows(LlmException.class, () -> reader.describe("image/png", new byte[]{1}, ""));
        assertThrows(LlmException.class, () -> reader.describe("image/png", new byte[]{1}, ""));
    }

    private static final class FakeTransport implements HttpTransport {
        private final Deque<HttpTransport.Reply> replies = new ArrayDeque<>();
        private final List<String> urls = new ArrayList<>();
        private final List<String> bodies = new ArrayList<>();
        private final List<Duration> timeouts = new ArrayList<>();

        void enqueue(HttpTransport.Reply reply) {
            replies.add(reply);
        }

        @Override
        public Reply post(String url, String jsonBody, Duration timeout, String bearerToken)
                throws IOException {
            urls.add(url);
            bodies.add(jsonBody);
            timeouts.add(timeout);
            return replies.isEmpty() ? new HttpTransport.Reply(500, "{}") : replies.poll();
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
    }
}
