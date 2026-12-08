package com.cp.agent.llm;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.util.Map;

public record LlmSettings(String baseUrl, String apiKey, String model, int timeoutSeconds) {
    public static LlmSettings load() {
        // 单独加载本模块自带配置，避免以后接入宿主应用时被同名资源遮蔽。
        try (var stream = LlmSettings.class.getResourceAsStream("application.yml")) {
            if (stream == null) {
                throw new IllegalStateException("缺少模型客户端配置 application.yml");
            }
            var yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
            Map<?, ?> root = yaml.load(stream);
            Map<?, ?> cp = (Map<?, ?>) root.get("cp");
            Map<?, ?> defaults = (Map<?, ?>) cp.get("llm");
            return new LlmSettings(read(defaults, "base-url", "CP_LLM_BASE_URL"),
                    read(defaults, "api-key", "CP_LLM_API_KEY"),
                    read(defaults, "model", "CP_LLM_MODEL"),
                    Integer.parseInt(read(defaults, "timeout-seconds", "CP_LLM_TIMEOUT_SECONDS")));
        } catch (IOException exception) {
            throw new IllegalStateException("读取模型客户端配置失败", exception);
        }
    }

    private static String read(Map<?, ?> defaults, String key, String environmentKey) {
        String property = System.getProperty("cp.llm." + key);
        if (property != null) {
            return property.strip();
        }
        String environment = System.getenv(environmentKey);
        return environment == null ? defaults.get(key).toString() : environment.strip();
    }

    @Override
    public String toString() {
        return "LlmSettings[model=" + model + ", timeoutSeconds=" + timeoutSeconds + "]";
    }
}
