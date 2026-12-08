package com.cp.agent.llm;

import java.io.IOException;
import java.time.Duration;

/**
 * 最小 HTTP 传输抽象。
 *
 * <p>刻意不借用 {@link java.net.http.HttpClient} 作为测试接缝：HttpClient 是抽象类，
 * 用 Mockito 之类的字节码工具去 mock 它，会把测试绑死在 mock 框架的可运行性上
 * （JDK 21 起自附加代理受限，inline mock maker 可能初始化失败）。
 * 收窄成这个单方法接口后，测试写一个匿名实现即可，不依赖任何 mock 框架。
 */
@FunctionalInterface
public interface HttpTransport {

    /** 发送 JSON POST，返回状态码与响应体原文。 */
    Reply post(String url, String jsonBody, Duration timeout, String bearerToken)
            throws IOException, InterruptedException;

    /** 传输结果。只保留判断成功与否所需的最少信息。 */
    record Reply(int status, String body) {
    }
}
