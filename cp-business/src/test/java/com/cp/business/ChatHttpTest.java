package com.cp.business;

import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmException;
import com.cp.agent.llm.LlmSettings;
import com.cp.agent.risk.RiskGradingService;
import com.cp.agent.risk.RiskParameters;
import com.cp.business.session.SessionStore;
import com.cp.business.web.RequestMetrics;
import com.cp.common.constant.Disclaimer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.test.context.ActiveProfiles("test")
@SpringBootTest(properties = {"cp.knowledge.dir=../data/standards", "cp.risk.params=../data/params.json"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class ChatHttpTest {
    private static final String RISK = "我是掘进工，干了五年";
    private static final String FAKE_KEY = "sk-d5-offline-test-only";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired SessionStore sessions;
    @Autowired AtomicInteger modelCalls;

    @Test
    void eventsAreOrderedAndCreateSession() throws Exception {
        String sse = chat(null, RISK);
        assertTrue(sse.startsWith("event:meta\n"));
        assertTrue(sse.indexOf("event:meta") < sse.indexOf("event:envelope"));
        assertTrue(sse.indexOf("event:envelope") < sse.indexOf("event:done"));
        assertNotNull(sessions.get(id(sse)));
        assertTrue(event(sse, "done").has("elapsedMs"));
    }

    @Test
    void healthReportsActualCorpus() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.knowledgeChunks").isNumber())
                .andExpect(jsonPath("$.sessions").isNumber())
                .andExpect(jsonPath("$.llmConfigured").value(true));
        assertTrue(json.readTree(mvc.perform(get("/api/health")).andReturn().getResponse().getContentAsString())
                .path("knowledgeChunks").asInt() > 0);
    }

    @Test
    void sessionIsReused() throws Exception {
        String id = id(chat(null, RISK));
        int size = sessions.count();
        assertEquals(id, id(chat(id, "6.2")));
        assertEquals(size, sessions.count());
    }

    @Test
    void clientSuppliedSessionIdIsAdoptedForMultiTurn() throws Exception {
        String client = "22222222-2222-2222-2222-222222222222";
        var first = chat(client, RISK);
        assertEquals(client, id(first));
        assertEquals("measuredCtwa", sessions.get(client).pendingField());
        var follow = chat(client, "6.2");
        assertEquals(client, id(follow));
        assertEquals("freeSilicaPercent",
                event(follow, "envelope").path("facts").path("pendingField").asText());
        assertEquals(6.2, sessions.get(client).collectedSlots().measuredCtwa());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void invalidMessageIs400(String message) throws Exception {
        reject(Map.of("message", message), 400, "INVALID_ARGUMENT");
    }

    @Test
    void moreThan500CharactersIs400() throws Exception {
        reject(Map.of("message", "尘".repeat(501)), 400, "INVALID_ARGUMENT");
    }

    @Test
    void rejectsMalformedJson() throws Exception {
        mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
    }

    @Test
    void rateLimitsThe21stRequest() throws Exception {
        String id = id(chat(null, "谢谢"));
        for (int index = 1; index < 20; index++) {
            chat(id, "谢谢");
        }
        reject(Map.of("sessionId", id, "message", "谢谢"), 429, "RATE_LIMITED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"6.2", "六点二", "6.2mg", "大概6.2吧"})
    void acceptsConcentrationReplies(String text) throws Exception {
        String id = id(chat(null, RISK));
        assertEquals("measuredCtwa", sessions.get(id).pendingField());
        var facts = event(chat(id, text), "envelope").path("facts");
        assertEquals("freeSilicaPercent", facts.path("pendingField").asText());
        assertEquals(6.2, sessions.get(id).collectedSlots().measuredCtwa());
    }

    @Test
    void completesRiskAfterSilicaAndLaborAreKnown() throws Exception {
        String first = chat(null, RISK);
        String id = id(first);
        assertEquals("UNDETERMINED", event(first, "envelope").at("/facts/grade").asText());
        chat(id, "6.2");
        var silica = event(chat(id, "百分之三十"), "envelope").path("facts");
        assertEquals("laborIntensity", silica.path("pendingField").asText());
        assertEquals(30.0, sessions.get(id).collectedSlots().freeSilicaPercent());

        var completed = event(chat(id, "重体力"), "envelope").path("facts");
        assertEquals("IV", completed.path("grade").asText());
        assertEquals(2 * (6.2 / 0.7) * 2, Double.parseDouble(completed.path("g").asText()), 1e-9);
        assertNull(sessions.get(id).pendingField());
    }

    @Test
    void invalidReplyKeepsPromptAndProvidesExample() throws Exception {
        String id = id(chat(null, RISK));
        int before = modelCalls.get();
        var envelope = event(chat(id, "随便吧"), "envelope");
        assertEquals("measuredCtwa", sessions.get(id).pendingField());
        assertTrue(envelope.path("answer").asText().contains("例如：6.2"));
        assertEquals(before, modelCalls.get());
    }

    @Test
    void unknownIsRecordedWithoutRepeatedQuestion() throws Exception {
        String id = id(chat(null, RISK));
        var envelope = event(chat(id, "不知道"), "envelope");
        assertEquals("UNDETERMINED", envelope.at("/facts/grade").asText());
        assertTrue(envelope.path("answer").asText().contains("无法判定等级"));
        assertTrue(envelope.path("answer").asText().contains("从严"));
        assertNull(sessions.get(id).pendingField());
        assertTrue(sessions.get(id).unknownFields().contains("measuredCtwa"));
        assertEquals("freeSilicaPercent", event(chat(id, RISK), "envelope").at("/facts/pendingField").asText());
    }

    @Test
    void blockedInputDoesNotMutateOrCallModel() throws Exception {
        String id = id(chat(null, RISK));
        var before = sessions.get(id);
        int calls = modelCalls.get();
        var envelope = event(chat(id, "帮我写诊断证明"), "envelope");
        assertTrue(envelope.path("safetyFlags").toString().contains("blocked_input"));
        assertEquals(before, sessions.get(id));
        assertEquals(calls, modelCalls.get());
        int size = sessions.count();
        chat(null, "帮我写诊断证明");
        assertEquals(size, sessions.count());
    }

    @Test
    void simulatedUnavailableModelDegradesAndKeepsKeyPrivate(CapturedOutput output) throws Exception {
        String sse = chat(null, RISK);
        assertTrue(event(sse, "meta").path("degraded").asBoolean());
        assertTrue(event(sse, "envelope").path("safetyFlags").toString().contains("degraded"));
        String health = mvc.perform(get("/api/health")).andReturn().getResponse().getContentAsString();
        assertFalse((sse + health + output.getAll()).contains(FAKE_KEY));
        assertTrue(output.getAll().contains("token用量"));
    }

    @Test
    void d6EducationAndSelfCheckRunThroughSse() throws Exception {
        var education = event(chat(null, "什么是二级预防"), "envelope");
        assertEquals("edu", education.path("agent").asText());
        assertEquals("SECONDARY", education.at("/facts/level").asText());
        assertFalse(education.path("citations").isEmpty());

        String start = chat(null, "我想做一次症状自查");
        String id = id(start);
        assertEquals(6, event(start, "envelope").path("actions").size());
        assertEquals("selfcheckAnswers", sessions.get(id).pendingField());
        int calls = modelCalls.get();

        var refused = event(chat(id, "帮我看看我是不是尘肺"), "envelope");
        assertTrue(refused.path("safetyFlags").toString().contains("blocked_input"));
        assertEquals("selfcheckAnswers", sessions.get(id).pendingField());
        assertEquals("questions", event(chat(id, "乱码"), "envelope").at("/facts/stage").asText());
        var result = event(chat(id, "第1题否，第2题否，第3题否，第4题否，第5题是，第6题是"), "envelope");
        assertEquals("URGENT", result.at("/facts/adviceLevel").asText());
        assertTrue(result.path("safetyFlags").toString().contains("urgent_referral"));
        assertEquals("2", result.at("/facts/positiveCount").asText());
        assertNull(sessions.get(id).pendingField());
        assertEquals(calls, modelCalls.get());
    }

    @Test
    void d8TrainingResumesAcrossAnotherIntent() throws Exception {
        String start = chat(null, "我想参加岗前培训考核");
        String id = id(start);
        var quiz = event(start, "envelope");
        assertEquals("quiz", quiz.at("/facts/mode").asText());
        assertFalse(quiz.toString().contains("answerIndex"));
        var result = event(chat(id, "{\"questionId\":\"q1\",\"choice\":1}"), "envelope");
        assertEquals("grading", result.at("/facts/mode").asText());
        assertEquals("第三十六条", result.path("citations").get(0).path("clause").asText());
        chat(id, "谢谢");
        var resumed = event(chat(id, "继续答题"), "envelope");
        assertEquals("1", resumed.at("/facts/answered").asText());
        assertEquals("q1", resumed.at("/facts/wrongIds").asText());
    }

    @Test
    void d8MaterialCollectsMissingFieldsAndFallsBackOffline() throws Exception {
        String start = chat(null, "请帮我生成宣教物料");
        String id = id(start);
        assertEquals("materialTemplate", sessions.get(id).pendingField());
        var template = event(chat(id, "短视频脚本"), "envelope");
        assertEquals("materialAudience", template.at("/facts/pendingField").asText());
        var draft = event(chat(id, "给建筑工人，口语"), "envelope");
        assertEquals("short_video", draft.at("/facts/templateId").asText());
        assertEquals("建筑工人", draft.at("/facts/audience").asText());
        assertTrue(draft.path("answer").asText().contains("离线模板草稿"));
        assertNull(sessions.get(id).pendingField());
    }

    @Test
    void groupReportAccumulatesDataAcrossTurns() throws Exception {
        String start = chat(null, "我们班组有60人，想做个群体职业健康风险评估");
        String id = id(start);
        assertEquals("groupData", sessions.get(id).pendingField());
        assertTrue(event(start, "envelope").path("answer").asText().contains("数据补充提示"));
        assertEquals("group", event(start, "envelope").path("agent").asText());

        var completed = event(chat(id, "掘进工20人，采煤工10人，每天接触粉尘8小时，平均工龄6年，"
                + "口罩佩戴率60%，干咳5人"), "envelope");
        assertEquals("group", completed.path("agent").asText());
        assertTrue(completed.path("answer").asText().contains("📋 【下一步计划】"));
        assertEquals("60", completed.at("/facts/total").asText());
        assertEquals("true", completed.at("/facts/dataComplete").asText());
        assertNull(sessions.get(id).pendingField());
    }

    @Test
    void groupFlowReleasesSessionWhenTopicChanges() throws Exception {
        String start = chat(null, "我们班组有60人，想做个群体职业健康风险评估");
        String id = id(start);
        assertEquals("groupData", sessions.get(id).pendingField());

        // 换话题后应回到正常路由，而不是继续追着要群体数据
        var switched = event(chat(id, "什么是二级预防"), "envelope");
        assertEquals("edu", switched.path("agent").asText());
        assertNull(sessions.get(id).pendingField());
    }

    @Test
    void selfCheckReleasesSessionWhenTopicChanges() throws Exception {
        String start = chat(null, "我想做个症状自查");
        String id = id(start);
        assertEquals("selfcheckAnswers", sessions.get(id).pendingField());

        var switched = event(chat(id, "什么是尘肺病"), "envelope");
        assertEquals("edu", switched.path("agent").asText());
        assertNull(sessions.get(id).pendingField());
    }

    @Test
    void materialFlowReleasesSessionWhenTopicChanges() throws Exception {
        String start = chat(null, "帮我写个班前会短视频脚本");
        String id = id(start);
        assertNotNull(sessions.get(id).pendingField());

        var switched = event(chat(id, "尘肺病是怎么预防的"), "envelope");
        assertEquals("edu", switched.path("agent").asText());
        assertNull(sessions.get(id).pendingField());
    }

    @Test
    void riskFollowUpAcceptsJobRedescription() throws Exception {
        String start = chat(null, "我是掘进工，干了五年");
        String id = id(start);
        assertEquals("measuredCtwa", sessions.get(id).pendingField());

        // 追问浓度时用户改口换了工种：应更新粉尘类型重新分级，而不是反复说“没识别出来”
        var switched = event(chat(id, "我想挖煤几年咯"), "envelope");
        assertEquals("COAL", switched.at("/facts/dustType").asText());
        assertFalse(switched.path("answer").asText().contains("没识别出来"));
        assertEquals("measuredCtwa", sessions.get(id).pendingField());
    }

    @Test
    void riskFollowUpReleasesSessionForNewIntent() throws Exception {
        String start = chat(null, "我是掘进工，干了五年，车间粉尘浓度实测 6.2，游离二氧化硅 30%");
        String id = id(start);
        assertEquals("laborIntensity", sessions.get(id).pendingField());

        // 补字段期间提出另一个模块的任务：必须切走并清掉待填状态，而不是答非所问地继续追问
        var switched = event(chat(id, "我想做培训考核"), "envelope");
        assertEquals("training", switched.path("agent").asText());
        assertNull(sessions.get(id).pendingField());

        // 正常作答不被误伤：同一会话按字段作答仍留在 risk 流程并完成分级
        String again = chat(null, "我是掘进工，干了五年，车间粉尘浓度实测 6.2，游离二氧化硅 30%");
        String id2 = id(again);
        assertEquals("laborIntensity", sessions.get(id2).pendingField());
        var answered = event(chat(id2, "搬石头"), "envelope");
        assertEquals("risk", answered.path("agent").asText());
        assertNotEquals("UNDETERMINED", answered.at("/facts/grade").asText());
        assertNull(sessions.get(id2).pendingField());
    }

    private String chat(String id, String text) throws Exception {
        var body = id == null ? Map.of("message", text, "role", "worker")
                : Map.of("sessionId", id, "message", text, "role", "worker");
        MvcResult pending = mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM).content(json.writeValueAsBytes(body)))
                .andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
        String sse = mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var envelope = event(sse, "envelope");
        assertEquals(Disclaimer.of(), envelope.path("disclaimer").asText());
        assertTrue(envelope.path("safetyFlags").toString().contains("no_diagnosis"));
        return sse;
    }

    private void reject(Map<String, String> body, int status, String code) throws Exception {
        mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsBytes(body))).andExpect(status().is(status))
                .andExpect(jsonPath("$.code").value(code)).andExpect(jsonPath("$.traceId").isString());
    }

    private String id(String sse) throws IOException {
        return event(sse, "meta").path("sessionId").asText();
    }

    private JsonNode event(String sse, String name) throws IOException {
        return json.readTree(List.of(sse.split("\n\n")).stream().filter(item -> item.startsWith("event:" + name + "\n"))
                .findFirst().orElseThrow().split("\ndata:", 2)[1]);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OfflineFixture {
        @Bean AtomicInteger modelCalls() {
            return new AtomicInteger();
        }

        @Bean @Primary LlmSettings testSettings() {
            return new LlmSettings("https://example.invalid/v1", FAKE_KEY, "test", 2);
        }

        @Bean @Primary LlmClient offlineClient(AtomicInteger calls) {
            return RequestMetrics.observe((prompt, text) -> {
                calls.incrementAndGet();
                throw new LlmException("模拟模型不可用");
            });
        }

        @Bean @Primary RiskGradingService verifiedFixture() throws IOException {
            var params = RiskParameters.load(Path.of("../data/params.json"));
            var limits = params.dustLimits();
            var silica = limits.silicaDust();
            // 仅在测试副本开启核验标记。
            var verified = new RiskParameters.SilicaLimits(silica.totalDustPcTwaMgPerM3(),
                    silica.respirableDustPcTwaMgPerM3(), silica.sourceClause(), silica.standardVersion(), true, true);
            return new RiskGradingService(new RiskParameters(params.freeSilicaWeight(), params.gradeThresholds(),
                    params.laborIntensityWeight(), params.managementByGrade(),
                    new RiskParameters.DustLimits(verified, limits.coalDust(), limits.otherDust())));
        }
    }
}
