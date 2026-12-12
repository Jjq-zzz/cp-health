package com.cp.business.web;

import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public final class RequestMetrics extends OncePerRequestFilter {
    private static final ThreadLocal<Usage> ACTIVE = new ThreadLocal<>();
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(RequestMetrics.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !("/api/chat".equals(request.getServletPath()) || "/api/health".equals(request.getServletPath())
                || "/api/chat".equals(request.getRequestURI()) || "/api/health".equals(request.getRequestURI()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        var usage = new Usage();
        ACTIVE.set(usage);
        try (var ignored = MDC.putCloseable("traceId", UUID.randomUUID().toString())) {
            try {
                chain.doFilter(request, response);
            } finally {
                LOG.info("请求 {} {} 状态={} 耗时={}毫秒 模型调用={} token用量={} 降级={}",
                        request.getMethod(), request.getRequestURI(), response.getStatus(),
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), usage.calls,
                        usage.calls == 0 || usage.reportedCalls == usage.calls ? usage.tokens : "未完整报告",
                        usage.degraded);
            }
        } finally {
            ACTIVE.remove();
        }
    }

    public static String traceId() {
        String trace = MDC.get("traceId");
        return trace == null ? UUID.randomUUID().toString() : trace;
    }

    public static <T> T withUsage(java.util.function.Supplier<T> operation) {
        var previous = ACTIVE.get();
        ACTIVE.set(new Usage());
        try {
            return operation.get();
        } finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    public static void markDegraded() {
        var usage = ACTIVE.get();
        if (usage != null) usage.degraded = true;
    }

    public static boolean degraded() {
        Usage usage = ACTIVE.get();
        return usage != null && usage.degraded;
    }

    public static void recordTokens(long tokens) {
        Usage usage = ACTIVE.get();
        if (usage != null) {
            usage.tokens += tokens;
            usage.reportedCalls++;
        }
    }

    public static LlmClient observe(LlmClient client) {
        return (prompt, message) -> {
            Usage usage = ACTIVE.get();
            if (usage != null) {
                usage.calls++;
            }
            try {
                return client.complete(prompt, message);
            } catch (LlmException exception) {
                if (usage != null) {
                    usage.degraded = true;
                }
                throw exception;
            }
        };
    }

    private static final class Usage {
        private int calls;
        private int reportedCalls;
        private long tokens;
        private boolean degraded;
    }
}
