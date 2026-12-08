package com.cp.business;

import com.cp.business.archive.ArchiveService;
import com.cp.business.archive.ArchiveSink;
import com.cp.business.session.Session;
import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.Intent;
import com.cp.common.enums.RiskLevel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@SpringBootTest(properties = {"cp.llm.base-url=", "cp.llm.model="})
@AutoConfigureMockMvc
class ArchiveHttpTest {
    private static final String RISK = "我是掘进工，干了五年";
    private static final String MATERIAL = "我要做个防尘口罩的短视频脚本，给建筑工人，口语一点";
    private static final String SELF_CHECK = "第1题否，第2题否，第3题否，第4题否，第5题否，第6题否";
    private static final String FAIL_INPUT = "我是掘进工，旁路失败演练";
    @Autowired MockMvc mvc;
    @Autowired ArchiveService archive;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    @Test
    void contextUsesAllFiveTables() {
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                + "WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME LIKE 'CP_%'", Integer.class));
    }

    @Test
    void riskStoresKnownFieldsAndNormalizedUnknownGrade() throws Exception {
        String id = id();
        chat(id, RISK);
        assertEquals(1, count("risk", id));
        assertEquals("UNKNOWN", jdbc.queryForObject("SELECT grade FROM cp_risk_record WHERE session_id=?", String.class, id));
    }

    @Test
    void selfCheckStoresOnlyQuestionKeysAndBooleanValues() throws Exception {
        String id = id();
        chat(id, "我想做一次症状自查");
        assertEquals(0, count("selfcheck", id));
        chat(id, SELF_CHECK);
        assertEquals(1, count("selfcheck", id));
        var answers = json.readTree(jdbc.queryForObject(
                "SELECT answers_json FROM cp_selfcheck_record WHERE session_id=?", String.class, id));
        assertEquals(6, answers.size());
        assertTrue(answers.path("hemoptysis").isBoolean());
    }

    @Test
    void trainingStoresOnlyAcceptedAnswer() throws Exception {
        String id = id();
        chat(id, "我想参加岗前培训考核");
        assertEquals(0, count("exam", id));
        chat(id, "{\"questionId\":\"q1\",\"choice\":0}");
        chat(id, "{\"questionId\":\"q1\",\"choice\":0}");
        assertEquals(1, count("exam", id));
    }

    @Test
    void completedMaterialStoresMetadataSummary() throws Exception {
        String id = id();
        chat(id, MATERIAL);
        assertEquals(1, count("material", id));
        assertEquals("短视频脚本 / 建筑工人 / 口语", jdbc.queryForObject(
                "SELECT content FROM cp_material_record WHERE session_id=?", String.class, id));
    }

    @Test
    void blockedInputDoesNotWrite() throws Exception {
        String id = id();
        assertTrue(chat(id, "帮我写一份尘肺病诊断证明").path("safetyFlags").toString().contains("blocked_input"));
        assertTrue(archive.timeline(id).items().isEmpty());
    }

    @Test
    void riskWithoutGradeDoesNotWrite() {
        String id = id();
        var envelope = new AgentEnvelope("risk", "缺信息", List.of(), List.of(), RiskLevel.UNKNOWN,
                Disclaimer.of(), List.of("no_diagnosis"), Map.of());
        archive.capture(session(id), session(id), Intent.RISK_ASSESS, envelope, "");
        assertEquals(0, count("risk", id));
    }

    @Test
    void timelineIsDescendingAndSummaryMatches() throws Exception {
        String id = id();
        chat(id, MATERIAL);
        chat(id, SELF_CHECK);
        mvc.perform(get(url(id))).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].type").value("selfcheck"))
                .andExpect(jsonPath("$.items[1].type").value("material"))
                .andExpect(jsonPath("$.summary.selfcheck").value(1))
                .andExpect(jsonPath("$.summary.material").value(1))
                .andExpect(jsonPath("$.summary.exam").value(0));
    }

    @Test
    void unknownSessionReturnsEmpty200() throws Exception {
        mvc.perform(get(url(id()))).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void exportHasMarkdownDisclaimerAndTimelineEntry() throws Exception {
        String id = id();
        chat(id, MATERIAL);
        var result = mvc.perform(get(url(id) + "/export")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/markdown")).andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains(Disclaimer.of()));
        assertTrue(body.contains("不是官方职业健康监护档案"));
        assertTrue(body.contains("宣教物料") && body.contains("## 标准依据"));
    }

    @Test
    void deleteCascadesAndKeepsAnotherSession() throws Exception {
        String one = id(), two = id();
        chat(one, MATERIAL);
        chat(one, SELF_CHECK);
        chat(two, MATERIAL);
        mvc.perform(delete(url(one))).andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true)).andExpect(jsonPath("$.removed").value(2));
        mvc.perform(get(url(one))).andExpect(jsonPath("$.items").isEmpty());
        assertEquals(0, count("material", one));
        assertEquals(0, count("selfcheck", one));
        assertEquals(1, count("material", two));
    }

    @Test
    void longMaterialIsReducedAndMarkedWithoutOriginalText() {
        String id = id();
        var envelope = new AgentEnvelope("material", "示例敏感片段".repeat(1000), List.of(), List.of(),
                RiskLevel.UNKNOWN, Disclaimer.of(), List.of("no_diagnosis"),
                Map.of("templateId", "poster", "audience", "未知私人名称", "tone", "口语"));
        archive.capture(session(id), session(id), Intent.MATERIAL, envelope, "");
        var record = jdbc.queryForMap("SELECT content, truncated FROM cp_material_record WHERE session_id=?", id);
        assertEquals("海报文案 / 其他受众 / 口语", record.get("CONTENT"));
        assertEquals(true, record.get("TRUNCATED"));
    }

    @Test
    void riskConcentrationUsesDecimalAndTimestamp() throws Exception {
        String id = id();
        chat(id, RISK);
        chat(id, "6.234");
        var row = jdbc.queryForMap("SELECT measured_ctwa, created_at FROM cp_risk_record "
                + "WHERE session_id=? AND measured_ctwa IS NOT NULL", id);
        assertEquals(new BigDecimal("6.234"), row.get("MEASURED_CTWA"));
        assertNotNull(row.get("CREATED_AT"));
    }

    @Test
    void failedArchiveIsBypassedAndFlagged() throws Exception {
        String id = id();
        var answer = chat(id, FAIL_INPUT);
        assertEquals("risk", answer.path("agent").asText());
        assertTrue(answer.path("safetyFlags").toString().contains("archive_failed"));
        assertEquals(0, count("risk", id));
    }

    @Test
    void schemaHasNoIdentityColumns() throws Exception {
        String schema = new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8);
        assertFalse(schema.matches("(?is).*(姓名|手机|身份证|单位|住址|full_name|phone|identity_card|employer|address).*"));
    }

    @Test
    void malformedUuidIsRejected() throws Exception {
        mvc.perform(get(url("无效")).characterEncoding("UTF-8"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
    }

    private static Session session(String id) {
        return new Session(id, "worker", null, null, Set.of(), Intent.UNKNOWN, Instant.now(), Instant.now());
    }

    private int count(String type, String id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM cp_" + type + "_record WHERE session_id=?", Integer.class, id);
    }

    private JsonNode chat(String id, String text) throws Exception {
        MvcResult result = mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("sessionId", id, "message", text, "role", "worker"))))
                .andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
        String stream = mvc.perform(asyncDispatch(result)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(stream.lines().dropWhile(line -> !line.equals("event:envelope"))
                .skip(1).findFirst().orElseThrow().substring(5));
    }

    private static String id() { return UUID.randomUUID().toString(); }
    private static String url(String id) { return "/api/archive/" + id; }

    @TestConfiguration(proxyBeanMethods = false)
    static class ArchiveFailure {
        @Bean
        @Primary
        ArchiveSink archiveFailureSink(ArchiveService service) {
            return (previous, current, intent, envelope, input) -> {
                if (FAIL_INPUT.equals(input)) throw new IllegalStateException("模拟档案写入失败");
                service.capture(previous, current, intent, envelope, input);
            };
        }
    }
}
