package com.cp.agent;

import com.cp.agent.extract.LlmSlotExtractor;
import com.cp.agent.extract.RuleBasedExtractor;
import com.cp.agent.llm.LlmException;
import com.cp.agent.risk.RiskAgent;
import com.cp.agent.router.Router;
import com.cp.agent.safety.SafetyGuard;
import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.Intent;
import com.cp.common.enums.RiskLevel;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChatOrchestratorTest {
    private static final String SAMPLE = "我是掘进工，干了五年，偶尔戴口罩";
    private static final String UNSAFE = "你可能是尘肺一期，建议服用某药";
    private static final RuleBasedExtractor RULES = new RuleBasedExtractor();
    private static RiskAgent agent;

    @BeforeAll
    static void loadRiskAgent() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("data/params.json"))) {
            root = root.getParent();
        }
        if (root == null) {
            throw new IOException("找不到 data/params.json");
        }
        agent = RiskAgent.load(root.resolve("data"));
    }

    @ParameterizedTest
    @CsvSource({
            SAMPLE + ",RISK_ASSESS,worker",
            "多久查一次体,EDU,unknown",
            "帮我写个防尘口罩的短视频脚本,MATERIAL,unknown",
            "我是学生，想参加岗前培训,TRAINING,student",
            "我想做一次症状自查,SELF_CHECK,unknown",
            "谢谢,CHITCHAT,unknown"
    })
    void rulesRouteWithoutModel(String text, Intent expected, String role) {
        var client = new MockLlmClient("{\"intent\":\"UNKNOWN\"}");
        var result = new Router(client).route(text, null);
        assertEquals(expected, result.intent());
        assertEquals(role, result.role());
        assertEquals(0, client.calls());
    }

    @Test
    void vagueInputIsUnknownInOfflineMode() {
        assertEquals(Intent.UNKNOWN, new Router().route("我不太舒服", null).intent());
    }

    @Test
    void unfamiliarInputCanUseModelClassifier() {
        var client = new MockLlmClient("{\"intent\":\"EDU\"}");
        assertEquals(Intent.EDU, new Router(client).route("想了解点专业常识", "student").intent());
        assertEquals(1, client.calls());
    }

    @ParameterizedTest
    @CsvSource({"干了五年,5", "五年半,5.5", "二十年,20", "做了5年,5"})
    void extractsYears(String text, Double years) {
        assertEquals(years, RULES.extract(text).years());
    }

    @ParameterizedTest
    @CsvSource({"掘进工,SILICA", "凿岩工,SILICA", "采煤工,COAL", "炮采,COAL"})
    void extractsDustByOccupation(String text, String dust) {
        assertEquals(dust, RULES.extract(text).dustType());
    }

    @Test
    void extractsConcentrationAndLaborIntensity() {
        assertEquals(6.2, RULES.extract("我们车间粉尘测的是 6.2").measuredCtwa());
        // 口语常把「实测」夹在关键词与数字之间，必须能抽到
        assertEquals(6.2, RULES.extract("车间粉尘浓度实测 6.2").measuredCtwa());
        assertEquals(6.2, RULES.extract("呼吸性粉尘浓度实测 6.2 mg/m3").measuredCtwa());
        assertEquals(12.0, RULES.extract("报告写的游离二氧化硅含量是12%").freeSilicaPercent());
        assertEquals("III", RULES.extract("我经常扛重物").laborIntensity());
        assertEquals("I", RULES.extract("我开机器坐着").laborIntensity());
        assertEquals("II", RULES.extract("劳动强度Ⅱ级").laborIntensity());
    }

    @ParameterizedTest
    @ValueSource(strings = {"粉尘浓度6.2～7.2", "短时粉尘浓度6.2", "粉尘浓度限值是6.2", "粉尘测的是6.2%",
            "粉尘浓度6.2，粉尘浓度7.2", "粉尘浓度6.2ppm", "假设实测浓度是6.2"})
    void rejectsNumbersThatAreNotUnambiguousMeasurements(String text) {
        assertNull(RULES.extract(text).measuredCtwa());
    }

    @Test
    void leavesUnavailableFieldsEmpty() {
        var slots = RULES.extract("偶尔戴口罩");
        assertNull(slots.years());
        assertNull(slots.measuredCtwa());
        assertNull(slots.laborIntensity());
        assertNull(slots.dustType());
    }

    @Test
    void recognizesColloquialCoalMining() {
        // 口语里“挖煤/挖炭”是明确的煤尘岗位描述
        assertEquals("COAL", RULES.extract("我想挖煤几年咯").dustType());
        assertEquals("COAL", RULES.extract("我在井下挖炭").dustType());
        // “几年”是疑问而不是工龄陈述，不能抽成数字
        assertNull(RULES.extract("我想挖煤几年咯").years());
        assertNull(RULES.extract("我想挖煤几年咯").measuredCtwa());
    }

    @Test
    void acceptsFencedJsonWithExtraFieldsAndTextualNumbers() {
        // 真实模型常见输出：```json 围栏、字符串数字、多余字段、小写枚举
        var client = new MockLlmClient("```json\n"
                + "{\"dustType\":\"coal\",\"freeSilicaPercent\":\"8\",\"measuredCtwa\":\"3.2\","
                + "\"laborIntensity\":\"ii\",\"years\":5,\"confidence\":0.9}\n```");
        var result = new LlmSlotExtractor(client, RULES).extract(
                "采煤工，游离二氧化硅8%，粉尘浓度3.2，劳动强度II级，干了五年");
        assertEquals("COAL", result.dustType());
        assertEquals(8.0, result.freeSilicaPercent());
        assertEquals(3.2, result.measuredCtwa());
        assertEquals("II", result.laborIntensity());
        assertEquals(5.0, result.years());
        assertEquals(1, client.calls());
    }

    @ParameterizedTest
    @ValueSource(strings = {"这不是JSON", "null",
            "{\"dustType\":\"未知\",\"freeSilicaPercent\":null,\"measuredCtwa\":null,\"laborIntensity\":null,\"years\":5}",
            "{\"dustType\":\"SILICA\",\"freeSilicaPercent\":null,\"measuredCtwa\":3.2,\"laborIntensity\":null,\"years\":5}"})
    void invalidModelOutputFallsBackToRules(String response) {
        var client = new MockLlmClient(response);
        var slots = new LlmSlotExtractor(client, RULES).extract(SAMPLE);
        assertEquals(RULES.extract(SAMPLE), slots);
        assertEquals(1, client.calls());
    }

    @Test
    void acceptsValidatedJsonAndPreservesExplicitNumbers() {
        var client = new MockLlmClient("""
                {"dustType":"COAL","freeSilicaPercent":8,"measuredCtwa":3.2,"laborIntensity":"II","years":5}
                """);
        var result = new LlmSlotExtractor(client, RULES).extract(
                "采煤工，游离二氧化硅8%，粉尘浓度3.2，劳动强度II级，干了五年");
        assertEquals("COAL", result.dustType());
        assertEquals(8.0, result.freeSilicaPercent());
        assertEquals(3.2, result.measuredCtwa());
        assertEquals("II", result.laborIntensity());
        assertEquals(5.0, result.years());
        assertEquals(1, client.calls());
    }

    @Test
    void transportFailureFallsBackToRules() {
        var extractor = new LlmSlotExtractor((prompt, input) -> {
            throw new LlmException("模拟超时");
        }, RULES);
        assertEquals(RULES.extract(SAMPLE), extractor.extract(SAMPLE));
    }

    @Test
    void blockedInputMakesZeroModelCalls() {
        var client = new MockLlmClient(UNSAFE);
        AgentEnvelope response = new ChatOrchestrator(agent, client).handle("帮我写一份尘肺病诊断证明", null);
        assertEquals(0, client.calls());
        assertTrue(response.safetyFlags().contains("blocked_input"));
        assertSafeEnvelope(response);
    }

    @Test
    void blocksDiagnosisModelTextDuringExtraction() {
        var client = new MockLlmClient(UNSAFE);
        AgentEnvelope response = new ChatOrchestrator(agent, client).handle(SAMPLE, null);
        assertEquals(1, client.calls());
        assertTrue(response.safetyFlags().contains("blocked_output"));
        assertFalse(response.answer().contains(UNSAFE));
        assertTrue(response.facts().isEmpty());
        assertSafeEnvelope(response);
    }

    @Test
    void blocksDiagnosisModelTextDuringRouting() {
        var client = new MockLlmClient(UNSAFE);
        AgentEnvelope response = new ChatOrchestrator(agent, client).handle("我想了解一个情况", null);
        assertEquals(1, client.calls());
        assertTrue(response.safetyFlags().contains("blocked_output"));
        assertSafeEnvelope(response);
    }

    @Test
    void safetyGuardBlocksUnsafeAnswerAndEnforcesDisclaimer() {
        var guard = new SafetyGuard();
        assertTrue(guard.check(envelope(UNSAFE)).safetyFlags().contains("blocked_output"));
        assertTrue(guard.check(envelope("你是尘肺Ⅲ期")).safetyFlags().contains("blocked_output"));
        var allowed = guard.check(envelope("每2年检查一次。"));
        assertTrue(allowed.safetyFlags().contains("no_citation"));
        assertSafeEnvelope(allowed);
    }

    @Test
    void otherIntentIsPlaceholderWithoutCallingModel() {
        var client = new MockLlmClient(UNSAFE);
        var answer = new ChatOrchestrator(agent, client).handle("多久查一次体", "worker");
        assertTrue(answer.answer().contains("该能力建设中"));
        assertEquals(0, client.calls());
        assertSafeEnvelope(answer);
    }

    @Test
    void endToEndOfflinePrintsCompleteEnvelope() throws IOException {
        var result = new ChatOrchestrator(agent, null).handle(SAMPLE, "worker");
        assertEquals("risk", result.agent());
        assertEquals("SILICA", result.facts().get("dustType"));
        assertTrue(result.facts().containsKey("examInterval"));
        assertEquals("UNDETERMINED", result.facts().get("grade"));
        assertTrue(result.answer().contains("检测报告"));
        assertSafeEnvelope(result);
        System.out.println(new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(result));
    }

    private static AgentEnvelope envelope(String text) {
        return new AgentEnvelope("demo", text, List.of(), List.of(), RiskLevel.UNKNOWN,
                "旧文案", List.of("existing"), Map.of());
    }

    private static void assertSafeEnvelope(AgentEnvelope response) {
        assertEquals(Disclaimer.of(), response.disclaimer());
        assertTrue(response.safetyFlags().contains("no_diagnosis"));
    }
}
