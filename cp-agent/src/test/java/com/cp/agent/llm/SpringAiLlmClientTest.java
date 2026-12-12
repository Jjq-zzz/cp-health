package com.cp.agent.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SpringAiLlmClientTest {
    @Test
    void usesTheConfiguredPathAndPreservesLiteralJsonInPrompts() throws IOException {
        var request = new AtomicReference<String>();
        var attempts = new AtomicInteger();
        var status = new AtomicInteger(200);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/custom/chat/completions", exchange -> {
            attempts.incrementAndGet();
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String response = """
                    {"id":"mock","object":"chat.completion","created":1,"model":"local-test","choices":[
                    {"index":0,"message":{"role":"assistant","content":"{\\"intent\\":\\"EDU\\"}"},"finish_reason":"stop"}],
                    "usage":{"prompt_tokens":3,"completion_tokens":2,"total_tokens":5}}
                    """;
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        try {
            var usage = new AtomicLong();
            var settings = new LlmSettings("http://127.0.0.1:" + server.getAddress().getPort() + "/custom",
                    "local-test-key", "local-test", 3);
            var client = new SpringAiLlmClient(settings, usage::set);
            String system = "只输出 {\"intent\":\"EDU\"}";
            assertEquals("{\"intent\":\"EDU\"}", client.complete(system, "什么是三级预防？"));
            var messages = new ObjectMapper().readTree(request.get()).path("messages");
            assertEquals(system, messages.path(0).path("content").asText());
            assertEquals(5, usage.get());
            status.set(503);
            assertThrows(LlmException.class, () -> client.complete(system, "第二条问题"));
            assertEquals(2, attempts.get(), "故障时只能发出一次请求");
        } finally {
            server.stop(0);
        }
    }
}
