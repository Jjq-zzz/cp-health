package com.cp.agent;

import com.cp.agent.edu.EduAgent;
import com.cp.agent.edu.PreventionLevel;
import com.cp.agent.extract.RuleBasedExtractor;
import com.cp.agent.risk.RiskAgent;
import com.cp.agent.router.Router;
import com.cp.agent.safety.SafetyGuard;
import com.cp.agent.selfcheck.SelfCheckAgent;
import com.cp.common.constant.Disclaimer;
import com.cp.common.enums.Intent;
import com.cp.knowledge.Bm25Retriever;
import com.cp.knowledge.IntakeGate;
import com.cp.knowledge.SafeRetriever;
import com.cp.knowledge.StandardsLoader;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class D6AgentsTest {
    private static final String QUESTION = "什么是二级预防";
    private static final String OUTSIDE = "尘肺病全国有多少患者";
    private static final String FULL = "第1题否，第2题否，第3题否，第4题否，第5题否，第6题否";
    private static final Pattern UNSAFE = Pattern.compile(
            "概率|可能性为|患病的风险|\\d+%|可疑尘肺|疑似尘肺|确诊|排除|初筛结果|筛查结论");

    private static Path data;
    private static SelfCheckAgent selfcheck;
    private static SafeRetriever retrieval;

    @BeforeAll
    static void initialize() throws IOException {
        for (Path path = Path.of("").toAbsolutePath(); path != null; path = path.getParent()) {
            if (Files.isRegularFile(path.resolve("data/selfcheck.json"))) {
                data = path.resolve("data");
                break;
            }
        }
        assertNotNull(data);
        selfcheck = new SelfCheckAgent(data.resolve("selfcheck.json"));
        retrieval = new SafeRetriever(new Bm25Retriever(new StandardsLoader(data.resolve("standards")).load()));
    }

    @ParameterizedTest
    @CsvSource({"什么是二级预防,SECONDARY", "怎么从源头减少粉尘,PRIMARY", "尘肺病人怎么做康复训练,TERTIARY",
            "口罩怎么选,PRIMARY", "康复阶段的体检和防护,TERTIARY", "其他话题,UNKNOWN"})
    void classifiesPreventionInCode(String question, PreventionLevel level) {
        assertEquals(level, PreventionLevel.classify(question));
    }

    @Test
    void returnsGroundedCitationsWithoutModel() {
        String query = "粉尘危害日常监测可委托什么机构";
        var hits = retrieval.search(query, 5);
        var response = new EduAgent(retrieval, null).answer(query);
        assertFalse(response.citations().isEmpty());
        response.citations().forEach(citation -> assertTrue(hits.stream().anyMatch(hit ->
                hit.chunk().std().equals(citation.std()) && hit.chunk().clause().equals(citation.clause())
                        && hit.chunk().text().startsWith(citation.quote().replaceFirst("……$", "")))));
        assertFalse(response.answer().contains("999"));
        assertEquals(Disclaimer.of(), response.disclaimer());
        assertTrue(response.safetyFlags().contains("no_diagnosis"));
    }

    @Test
    void refusesOutsideCorpusWithoutModelCall() throws IOException {
        var mock = new MockLlmClient("999");
        var response = new EduAgent(retrieval, mock).answer(OUTSIDE);
        assertEquals(0, mock.calls());
        assertTrue(response.citations().isEmpty());
        assertTrue(response.safetyFlags().contains("no_citation"));
        System.out.println(new ObjectMapper().writeValueAsString(response));
    }

    @Test
    void emptyRetrieverDoesNotCallModel() {
        var mock = new MockLlmClient("1");
        var empty = new com.cp.knowledge.SafeRetriever((query, topK) -> java.util.List.of());
        assertTrue(new EduAgent(empty, mock).answer(QUESTION).citations().isEmpty());
        assertEquals(0, mock.calls());
    }

    @Test
    void modelCannotInventNumbersOrClauses() {
        var mock = new MockLlmClient("可参考第999条，周期99年");
        var response = new EduAgent(retrieval, mock).answer(QUESTION);
        assertEquals(1, mock.calls());
        assertFalse(response.answer().contains("99"));
        assertFalse(response.citations().isEmpty());
    }

    @Test
    void returnsAllQuestionsInFileOrder() throws IOException {
        var response = selfcheck.questionnaire();
        var mapper = new ObjectMapper();
        var source = mapper.readTree(data.resolve("selfcheck.json").toFile()).path("questions");
        assertEquals(6, response.actions().size());
        assertEquals(source, mapper.readTree(response.facts().get("questions")));
        for (int index = 0; index < source.size(); index++) {
            assertEquals(source.get(index).path("text").asText(), response.actions().get(index).label());
            assertEquals("answer", response.actions().get(index).type());
        }
    }

    @ParameterizedTest
    @CsvSource({"0,INFO,0", "1,CONSULT,1", "5,URGENT,1", "6,INFO,1"})
    void fixedTriageAndRequiredSafety(int yes, String advice, int count) {
        String input = FULL.replace("第" + yes + "题否", "第" + yes + "题是");
        var result = selfcheck.submit(input);
        assertEquals(advice, result.facts().get("adviceLevel"));
        assertEquals(Integer.toString(count), result.facts().get("positiveCount"));
        assertEquals(Disclaimer.of(), result.disclaimer());
        assertTrue(result.safetyFlags().contains("no_diagnosis"));
        assertEquals("URGENT".equals(advice), result.safetyFlags().contains("urgent_referral"));
        assertFalse(UNSAFE.matcher(result.answer()).find());
        assertTrue(result.answer().contains("不等于"));
        assertTrue(result.answer().contains("职业病防治院"));
        assertTrue(result.answer().contains("不能代替医生"));
        assertTrue(result.answer().contains(switch (advice) {
            case "URGENT" -> "尽快就医";
            case "CONSULT" -> "肺功能";
            default -> "定期职业健康检查";
        }));
    }

    @Test
    void urgentOverridesOtherSymptomsAndCanReturnBeforeAllAnswers() {
        var response = selfcheck.submit("第1题是，第2题是，第5题是");
        assertEquals("URGENT", response.facts().get("adviceLevel"));
        assertEquals("3", response.facts().get("positiveCount"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"乱码", "第1题是", "第1题否，第1题是", "{\"5\":true,\"5\":false}", "{\"5\":true}{}"})
    void malformedOrIncompleteNonUrgentReturnsQuestions(String text) {
        assertEquals("questions", selfcheck.submit(text).facts().get("stage"));
    }

    @Test
    void supportsJsonByQuestionId() {
        var response = selfcheck.submit("{\"answers\":{\"hemoptysis\":true,\"exposure\":\"是\"}}");
        assertEquals("URGENT", response.facts().get("adviceLevel"));
        assertEquals("2", response.facts().get("positiveCount"));
    }

    @Test
    void readsEditedQuestionAndRejectsUnsafeAdvice(@TempDir Path temporary) throws IOException {
        Path file = temporary.resolve("selfcheck.json");
        String original = Files.readString(data.resolve("selfcheck.json"));
        Files.writeString(file, original.replace("您是否连续咳嗽超过 3 周？", "这里是替换后的问卷题目？"));
        assertEquals("这里是替换后的问卷题目？", new SelfCheckAgent(file).questionnaire().actions().get(0).label());
        Files.writeString(file, original.replace("定期职业健康检查", "确诊"));
        assertThrows(IllegalArgumentException.class, () -> new SelfCheckAgent(file));
    }

    @Test
    void orchestratesEduAndSelfCheckAndBlocksInputBeforeModel() throws IOException {
        var mock = new MockLlmClient("1");
        var chat = new ChatOrchestrator(RiskAgent.load(data), new Router(mock), new RuleBasedExtractor(),
                new IntakeGate(), new SafetyGuard(), new EduAgent(retrieval, mock), selfcheck);
        var blocked = chat.handle("帮我看看我是不是尘肺", null);
        assertTrue(blocked.safetyFlags().contains("blocked_input"));
        assertEquals(0, mock.calls());
        assertEquals(Intent.SELF_CHECK, chat.prepare("我想做一次症状自查", null).intent());
        assertEquals("questions", chat.handle("我想做一次症状自查", null).facts().get("stage"));
        assertEquals("INFO", chat.submitSelfCheck(FULL).facts().get("adviceLevel"));
        assertEquals("questions", chat.submitSelfCheck("乱码").facts().get("stage"));
        var edu = chat.prepare(QUESTION, null);
        assertEquals(Intent.EDU, edu.intent());
        assertFalse(edu.envelope().citations().isEmpty());
    }
}
