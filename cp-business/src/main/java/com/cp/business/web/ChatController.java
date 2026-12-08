package com.cp.business.web;

import com.cp.business.chat.ChatService;
import com.cp.common.enums.Intent;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController
public final class ChatController {
    private final ChatService service;

    public ChatController(ChatService service) {
        this.service = service;
    }

    @PostMapping(path = "/api/chat", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> chat(@RequestBody ChatRequest request) throws IOException {
        validate(request);
        long start = System.nanoTime();
        var emitter = new SseEmitter();
        ChatService.Reply reply;
        try {
            reply = service.chat(request.sessionId(), request.message().strip(), request.role());
        } catch (ApiException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            LoggerFactory.getLogger(ChatController.class).error("聊天处理异常，类型={}", exception.getClass().getSimpleName());
            send(emitter, "error", ApiErrors.unavailable());
            emitter.complete();
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.TEXT_EVENT_STREAM).body(emitter);
        }
        boolean degraded = reply.envelope().safetyFlags().contains("degraded");
        send(emitter, "meta", new Meta(reply.sessionId(), reply.intent(), degraded));
        send(emitter, "envelope", reply.envelope());
        send(emitter, "done", new Done(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
        emitter.complete();
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body(emitter);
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

    private static void send(SseEmitter emitter, String event, Object data) throws IOException {
        emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
    }

    public record ChatRequest(String sessionId, String message, String role) {
    }

    private record Meta(String sessionId, Intent intent, boolean degraded) {
    }

    private record Done(long elapsedMs) {
    }
}
