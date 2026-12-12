package com.cp.business;

import com.cp.common.constant.Disclaimer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.test.context.ActiveProfiles("test")
@SpringBootTest(properties = {
        "cp.knowledge.dir=../data/standards",
        "cp.risk.params=../data/params.json",
        "cp.llm.base-url=",
        "cp.llm.model="
})
@AutoConfigureMockMvc
class ComplianceHttpTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void photoFallsBackToDescriptionWhenVisionIsOffline() throws Exception {
        var image = new MockMultipartFile("image", "scene.png", "image/png", new byte[]{1, 2, 3});
        mvc.perform(multipart("/api/compliance/photo").file(image))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.agent").value("compliance"))
                .andExpect(jsonPath("$.facts.stage").value("need_description"))
                .andExpect(jsonPath("$.facts.verdict").value("NEED_INFO"))
                .andExpect(jsonPath("$.disclaimer").value(Disclaimer.of()));
    }

    @Test
    void rejectsEmptyUnsupportedAndOversizedNoteUploads() throws Exception {
        mvc.perform(multipart("/api/compliance/photo").file(
                        new MockMultipartFile("image", "empty.png", "image/png", new byte[0])))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));

        mvc.perform(multipart("/api/compliance/photo").file(
                        new MockMultipartFile("image", "note.txt", "text/plain", new byte[]{1})))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        var image = new MockMultipartFile("image", "scene.png", "image/png", new byte[]{1});
        mvc.perform(multipart("/api/compliance/photo").file(image).param("note", "长".repeat(201)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
    }

    @Test
    void chatRoutesSceneDescriptionToComplianceAgent() throws Exception {
        var envelope = event(chat("我在井下掘进，现场扬尘很大，没戴口罩"), "envelope");
        assertEquals("compliance", envelope.path("agent").asText());
        assertEquals("DANGER", envelope.at("/facts/verdict").asText());
        assertEquals("必须整改", envelope.at("/facts/levelLabel").asText());
        assertTrue(envelope.path("answer").asText().contains("🔍 【隐患识别】："));
        assertTrue(envelope.path("answer").asText().contains("✅ 【整改建议】："));
        assertTrue(envelope.path("safetyFlags").toString().contains("no_diagnosis"));
    }

    private String chat(String text) throws Exception {
        MvcResult pending = mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsBytes(Map.of("message", text, "role", "worker"))))
                .andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
        return mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode event(String sse, String name) throws Exception {
        return json.readTree(List.of(sse.split("\n\n")).stream()
                .filter(item -> item.startsWith("event:" + name + "\n"))
                .findFirst().orElseThrow().split("\ndata:", 2)[1]);
    }
}
