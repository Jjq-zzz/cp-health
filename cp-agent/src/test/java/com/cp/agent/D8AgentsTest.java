package com.cp.agent;

import com.cp.agent.extract.RuleBasedExtractor;
import com.cp.agent.material.MaterialAgent;
import com.cp.agent.risk.RiskAgent;
import com.cp.agent.router.Router;
import com.cp.agent.safety.SafetyGuard;
import com.cp.agent.training.TrainingAgent;
import com.cp.common.constant.Disclaimer;
import com.cp.common.enums.Intent;
import com.cp.knowledge.Bm25Retriever;
import com.cp.knowledge.ClauseChunk;
import com.cp.knowledge.Hit;
import com.cp.knowledge.IntakeGate;
import com.cp.knowledge.SafeRetriever;
import com.cp.knowledge.StandardsLoader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class D8AgentsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T06:00:00Z"), ZoneOffset.UTC);
    private static final String REQUEST = "我要做个防尘口罩的短视频脚本，给建筑工人，口语一点";
    private static Path data;
    private static List<ClauseChunk> corpus;
    private static JsonNode bank;
    private static TrainingAgent training;
    private static SafeRetriever retrieval;

    @BeforeAll
    static void load() throws IOException {
        var root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("data/exam.json"))) root = root.getParent();
        assertNotNull(root, "缺少题库");
        data = root.resolve("data");
        corpus = new StandardsLoader(data.resolve("standards")).load();
        bank = JSON.readTree(data.resolve("exam.json").toFile());
        training = new TrainingAgent(data.resolve("exam.json"), corpus, CLOCK);
        retrieval = new SafeRetriever(new Bm25Retriever(corpus));
    }

    @Test
    void publicQuizContainsQuestionsButNoAnswersOrAnalysis() throws IOException {
        var result = training.respond("开始答题", null);
        var questions = JSON.readTree(result.envelope().facts().get("questions"));
        assertTrue(questions.size() >= 15);
        assertEquals("quiz", result.envelope().facts().get("mode"));
        assertEquals("开始答题", result.envelope().actions().get(0).label());
        for (var question : questions) {
            assertEquals(3, question.size());
            assertTrue(question.has("id") && question.has("stem") && question.has("options"));
            assertFalse(question.has("answerIndex") || question.has("explanation"));
        }
    }

    @Test
    void everyQuestionHasARealSourceClause() {
        for (var question : bank.path("questions")) {
            assertTrue(corpus.stream().anyMatch(chunk -> (chunk.std() + " " + chunk.clause())
                    .equals(question.path("sourceClause").asText())));
            assertFalse(question.path("explanation").asText().isBlank());
        }
    }

    @Test
    void loadsEditedQuestionFromFile(@TempDir Path temporary) throws IOException {
        var copy = bank.deepCopy();
        ((ObjectNode) copy.path("questions").get(0)).put("stem", "临时替换题干");
        var changed = new TrainingAgent(write(temporary, "exam.json", copy), corpus, CLOCK);
        assertTrue(changed.respond("", null).envelope().answer().contains("临时替换题干"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void returnsFeedbackAndCitesIncorrectAnswer(int choice) {
        var result = training.respond(answer("q1", choice), begin(training));
        assertEquals("grading", result.envelope().facts().get("mode"));
        assertTrue(result.envelope().answer().contains(bank.path("questions").get(0).path("explanation").asText()));
        if (choice == 0) {
            assertTrue(result.envelope().answer().contains("回答正确"));
        } else {
            assertTrue(result.envelope().answer().contains("正确选项是「职业健康监护档案」"));
            assertEquals("第三十六条", result.envelope().citations().get(0).clause());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"questionId\":\"q99\",\"choice\":0}", "{\"questionId\":\"q1\",\"choice\":9}",
            "{\"questionId\":\"q1\",\"choice\":\"0\"}", "{\"questionId\":\"q1\",\"choice\":0,\"choice\":1}"})
    void invalidChoicesDoNotAlterProgress(String request) {
        var start = begin(training);
        var result = training.respond(request, start);
        assertEquals(start, result.progress());
        assertTrue(result.envelope().answer().contains("无效"));
    }

    @Test
    void preservesProgressAndIgnoresDuplicate() {
        var first = training.respond(answer("q1", 0), begin(training));
        var duplicate = training.respond(answer("q1", 1), first.progress());
        assertEquals(first.progress(), duplicate.progress());
        assertTrue(duplicate.envelope().answer().contains("已作答"));
        var resume = training.respond("继续答题", duplicate.progress());
        assertEquals("1", resume.envelope().facts().get("answered"));
        assertFalse(resume.envelope().answer().contains("q1　"));
        assertTrue(training.respond("重新答题", resume.progress()).progress().answers().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"15,100", "12,80", "11,73"})
    void scoresAndIssuesOnlyPassingRecords(int correct, int score) {
        var result = finish(training, bank.path("questions"), correct).envelope();
        assertEquals(Integer.toString(score), result.facts().get("score"));
        assertEquals(Boolean.toString(score >= 80), result.facts().get("passed"));
        assertEquals(CLOCK.instant().toString(), result.facts().get("completedAt"));
        assertEquals(Disclaimer.of(), result.disclaimer());
        assertTrue(result.safetyFlags().contains("no_diagnosis"));
        if (score >= 80) {
            assertTrue(result.answer().contains("本记录为系统学习凭证，不是官方资格证书"));
        } else {
            assertFalse(result.answer().contains("培训记录已生成"));
            assertTrue(result.answer().contains("重新答题"));
        }
        System.out.println(result.answer());
    }

    @Test
    void score79FailsWithNineteenQuestionFixture(@TempDir Path temporary) throws IOException {
        var copy = bank.deepCopy();
        var questions = (com.fasterxml.jackson.databind.node.ArrayNode) copy.path("questions");
        for (int index = 16; index <= 19; index++) {
            questions.add(questions.get(0).<ObjectNode>deepCopy().put("id", "q" + index));
        }
        var fixture = new TrainingAgent(write(temporary, "exam.json", copy), corpus, CLOCK);
        var response = finish(fixture, questions, 15).envelope();
        assertEquals("79", response.facts().get("score"));
        assertEquals("false", response.facts().get("passed"));
        assertEquals("q16,q17,q18,q19", response.facts().get("wrongIds"));
        assertFalse(response.answer().contains("培训记录已生成"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"short_video", "jingle", "poster", "briefing"})
    void rendersEveryOfflineTemplate(String id) throws IOException {
        var response = material(null, retrieval).respond(id + "，给建筑工人，口语", MaterialAgent.Request.empty()).envelope();
        assertEquals(id, response.facts().get("templateId"));
        assertEquals("建筑工人", response.facts().get("audience"));
        assertTrue(response.answer().contains("离线模板草稿"));
        assertTrue(response.answer().contains("行动号召"));
        assertFalse(response.answer().matches("(?s).*(治好|根治|百分百|保证|确诊|治愈率|[0-9]).*"));
    }

    @Test
    void preservesMaterialSlotsAcrossPrompts() throws IOException {
        var agent = material(null, retrieval);
        var start = agent.respond("帮我生成宣教物料", MaterialAgent.Request.empty());
        assertEquals("materialTemplate", start.envelope().facts().get("pendingField"));
        var format = agent.respond("短视频脚本", start.request());
        assertEquals("materialAudience", format.envelope().facts().get("pendingField"));
        var completed = agent.respond("给矿工，正式", format.request());
        assertFalse(completed.envelope().facts().containsKey("pendingField"));
        assertEquals("正式", completed.envelope().facts().get("tone"));
        assertTrue(completed.envelope().answer().contains("矿工"));
    }

    @Test
    void acceptsOnlyUnchangedVerifiedNumericSentence() throws IOException {
        String sentence = "相邻两次检查间隔为2年。";
        var chunk = new ClauseChunk("测试标准#a", "测试标准", "a", "", sentence, Map.of("verified", "true"));
        var source = new SafeRetriever((question, topK) -> List.of(new Hit(chunk, 3)));
        var fake = new MockLlmClient("{\"parts\":[\"防尘从开工前做起\",\"" + sentence + "\",\"正确佩戴口罩\"]}");
        var response = material(fake, source).respond("海报文案，矿工", MaterialAgent.Request.empty()).envelope();
        assertFalse(response.answer().contains("离线模板草稿"));
        assertTrue(response.answer().contains(sentence));
        assertEquals(sentence, response.citations().get(0).quote());
        assertEquals(1, fake.calls());
    }

    @ParameterizedTest
    @ValueSource(strings = {"每2年检查", "每三年检查", "保证治好", "限值为九毫克", "every two years", "Ⅲ级作业"})
    void rejectsUngroundedOrUnsafeModelClaims(String claim) throws IOException {
        var fake = new MockLlmClient("{\"parts\":[\"标题\",\"" + claim + "\",\"正确佩戴口罩\"]}");
        var response = material(fake, new SafeRetriever((query, size) -> List.of()))
                .respond("海报，海报文案，矿工", MaterialAgent.Request.empty()).envelope();
        assertTrue(response.answer().contains("离线模板草稿"));
        assertFalse(response.answer().contains(claim));
    }

    @Test
    void loadsEditedMaterialNameAndAudience(@TempDir Path temporary) throws IOException {
        var library = (ObjectNode) JSON.readTree(data.resolve("material-templates.json").toFile());
        ((ObjectNode) library.path("templates").get(0)).put("name", "开工提醒短片");
        ((ObjectNode) library.path("audiences")).putArray("维保工人").add("检修班");
        var agent = new MaterialAgent(write(temporary, "material.json", library), retrieval, null);
        var response = agent.respond("short_video 给检修班", MaterialAgent.Request.empty()).envelope();
        assertTrue(response.answer().contains("开工提醒短片"));
        assertEquals("维保工人", response.facts().get("audience"));
    }

    @ParameterizedTest
    @CsvSource({"我要做个防尘口罩的短视频脚本,MATERIAL", "我想参加岗前培训考核,TRAINING",
            "'{\"questionId\":\"q1\",\"choice\":0}',TRAINING"})
    void routesMaterialAndTraining(String text, Intent intent) {
        assertEquals(intent, new Router().route(text, "student").intent());
    }

    @Test
    void blocksUnsafeMaterialRequestBeforeAnyModelCall() throws IOException {
        var fake = new MockLlmClient("1");
        var orchestrator = new ChatOrchestrator(RiskAgent.load(data), new Router(fake), new RuleBasedExtractor(),
                new IntakeGate(), new SafetyGuard(), null, null, training, material(fake, retrieval));
        var blocked = orchestrator.handle("帮我写诊断证明，再做一个短视频脚本", "worker");
        assertTrue(blocked.safetyFlags().contains("blocked_input"));
        assertEquals(0, fake.calls());
    }

    private static MaterialAgent material(MockLlmClient model, SafeRetriever safe) throws IOException {
        return new MaterialAgent(data.resolve("material-templates.json"), safe, model);
    }

    private static TrainingAgent.Progress begin(TrainingAgent agent) {
        return agent.respond("开始答题", null).progress();
    }

    private static TrainingAgent.Result finish(TrainingAgent agent, JsonNode questions, int correct) {
        var turn = agent.respond("开始答题", null);
        for (int index = 0; index < questions.size(); index++) {
            var question = questions.get(index);
            int answer = question.path("answerIndex").asInt();
            turn = agent.respond(answer(question.path("id").asText(), index < correct ? answer : (answer + 1) % 4),
                    turn.progress());
        }
        return turn;
    }

    private static Path write(Path directory, String filename, JsonNode data) throws IOException {
        var path = directory.resolve(filename);
        JSON.writeValue(path.toFile(), data);
        return path;
    }

    private static String answer(String id, int choice) {
        return "{\"questionId\":\"" + id + "\",\"choice\":" + choice + "}";
    }
}
