package com.cp.business.web;

import com.cp.business.chat.ChatService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.Intent;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController
public final class ChatController {
    private final ChatService service;
    private final ObjectMapper json;

    public ChatController(ChatService service, ObjectMapper json) {
        this.service = service;
        this.json = json;
    }

    @PostMapping(path = "/api/chat", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> chat(@RequestBody ChatRequest request) {
        validate(request);
        long start = System.nanoTime();
        ChatService.Reply reply;
        try {
            reply = service.chat(request.sessionId(), request.message().strip(), request.role());
        } catch (ApiException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            LoggerFactory.getLogger(ChatController.class).error("聊天处理异常，类型={}", exception.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.TEXT_EVENT_STREAM)
                    .body(stream -> send(stream, "error", ApiErrors.unavailable()));
        }
        boolean degraded = reply.envelope().safetyFlags().contains("degraded");
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header("X-Accel-Buffering", "no")
                .body(stream -> {
                    send(stream, "meta", new Meta(reply.sessionId(), reply.intent(), degraded));
                    sendAnswer(stream, reply.envelope());
                    send(stream, "envelope", reply.envelope());
                    send(stream, "done", new Done(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
                });
    }

    private static void validate(ChatRequest request) {
        if (request.message() == null || request.message().isBlank()
                || request.message().codePointCount(0, request.message().length()) > 500) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "消息长度须为 1 到 500 个字符。");
        }
        if (request.role() != null && !"worker".equals(request.role()) && !"student".equals(request.role())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "身份须为 worker 或 student。");
        }
        if (request.sessionId() != null) {
            try {
                if (!UUID.fromString(request.sessionId()).toString().equals(request.sessionId())) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException exception) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "会话编号格式无效。");
            }
        }
    }

    private void sendAnswer(OutputStream stream, AgentEnvelope envelope) throws IOException {
        if (envelope.answer() == null || "selfcheck".equals(envelope.agent())
                || envelope.safetyFlags().contains("blocked_input") || envelope.safetyFlags().contains("blocked_output")) {
            return;
        }

        // 只分段发送已经通过安全校验的结果，避免直接暴露模型的中间输出。
        String answer = envelope.answer();
        for (int offset = 0; offset < answer.length();) {
            int length = Math.min(80, answer.codePointCount(offset, answer.length()));
            int end = answer.offsetByCodePoints(offset, length);
            send(stream, "answer", new AnswerPart(answer.substring(offset, end)));
            offset = end;
        }
    }

    private void send(OutputStream stream, String event, Object data) throws IOException {
        String frame = "event:" + event + "\ndata:" + json.writeValueAsString(data) + "\n\n";
        stream.write(frame.getBytes(StandardCharsets.UTF_8));
        stream.flush();
    }

    public record ChatRequest(String sessionId, String message, String role) {
    }

    private record Meta(String sessionId, Intent intent, boolean degraded) {
    }

    private record AnswerPart(String text) {
    }

    private record Done(long elapsedMs) {
    }
}
