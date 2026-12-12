package com.cp.business.web;

import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public final class ApiErrors {
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorBody> handle(ApiException exception) {
        return ResponseEntity.status(exception.status()).contentType(MediaType.APPLICATION_JSON).body(
                new ErrorBody(exception.code(), exception.getMessage(), RequestMetrics.traceId()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorBody> invalidJson() {
        return handle(new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "请求体必须是有效的 JSON。"));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorBody> uploadTooLarge() {
        return handle(new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                "上传内容过大，请压缩后再试。"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorBody> unexpected(Exception exception) {
        // 只打类型会让线上问题变成黑盒：类型=UncategorizedSQLException 看不出是哪条 SQL、
        // 什么原因。这里补上根因消息（不含请求体与密钥），便于定位。
        Throwable root = exception;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        LoggerFactory.getLogger(ApiErrors.class).error("请求处理异常，类型={}，根因={}：{}",
                exception.getClass().getSimpleName(), root.getClass().getSimpleName(), root.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_JSON).body(unavailable());
    }

    static ErrorBody unavailable() {
        return new ErrorBody("SERVICE_UNAVAILABLE", "服务暂时不可用，请稍后再试。", RequestMetrics.traceId());
    }

    public record ErrorBody(String code, String message, String traceId) {
    }
}
