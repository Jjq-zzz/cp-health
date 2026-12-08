package com.cp.business;

import com.cp.common.constant.Disclaimer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.test.context.ActiveProfiles("test")
@SpringBootTest(properties = {"cp.knowledge.dir=../data/standards", "cp.risk.params=../data/params.json"})
@AutoConfigureMockMvc
class StaticResourcesTest {
    @Autowired MockMvc mvc;

    @Test
    void servesHomePageWithDisclaimer() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));
        // MockMvc 只记录转发，单独派发到静态资源处理器检查实际内容。
        var page = mvc.perform(get("/index.html")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML)).andReturn().getResponse();
        assertTrue(page.getContentAsString(StandardCharsets.UTF_8).contains(Disclaimer.of()));
    }

    @Test
    void servesJavaScriptAndCss() throws Exception {
        mvc.perform(get("/app.js")).andExpect(status().isOk()).andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("javascript")));
        mvc.perform(get("/styles.css")).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("text/css"));
    }

    @Test
    void homeContainsWorkerModeAndDisclaimer() throws Exception {
        String html = staticText("index.html");
        assertTrue(html.contains("data-role-choice=\"worker\"") && html.contains("id=\"worker\""));
        assertTrue(html.contains(Disclaimer.of()));
    }

    @Test
    void homeContainsArchiveAndReadAloudControls() throws Exception {
        String html = staticText("index.html");
        assertTrue(html.contains("id=\"worker-archive\"") && html.contains("data-tab=\"archive\""));
        assertTrue(html.contains("id=\"listen\"") && html.contains("朗读回答"));
    }

    @Test
    void appUsesFetchAndStreamDecoding() throws Exception {
        String script = staticText("app.js");
        assertTrue(script.contains("fetch(\"/api/chat\"") && script.contains(".getReader(")
                && script.contains("TextDecoder"));
        assertFalse(script.contains("EventSource"));
    }

    private static String staticText(String name) throws Exception {
        return new ClassPathResource("static/" + name).getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void staticFilesHaveNoExternalAddresses() throws Exception {
        Path staticRoot = new ClassPathResource("static").getFile().toPath();
        // 页面只依赖同源相对地址，扫描同时拒绝 HTTP、HTTPS 和协议相对外链。
        Pattern external = Pattern.compile("(?i)https?://|(?:[\"'(=]\\s*)//[a-z0-9]");
        try (var paths = Files.walk(staticRoot)) {
            for (Path path : paths.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().matches("(?i).+\\.(html|js|css)")).toList()) {
                assertFalse(external.matcher(Files.readString(path)).find(), () -> "静态资源包含外链 " + path);
            }
        }
    }
}
