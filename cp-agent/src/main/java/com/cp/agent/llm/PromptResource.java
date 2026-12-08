package com.cp.agent.llm;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class PromptResource {
    private PromptResource() {
    }

    public static String load(String filename) {
        try (var stream = PromptResource.class.getResourceAsStream("/prompts/" + filename)) {
            if (stream == null) {
                throw new IllegalStateException("缺少模型提示词 " + filename);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("读取模型提示词失败 " + filename, exception);
        }
    }
}
