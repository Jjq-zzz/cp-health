package com.cp.agent.compliance;

import com.cp.agent.llm.LlmException;
import com.cp.agent.router.Router;
import com.cp.agent.safety.SafetyGuard;
import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.envelope.Citation;
import com.cp.common.enums.Intent;
import com.cp.knowledge.ClauseChunk;
import com.cp.knowledge.StandardsLoader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class DustComplianceAgentTest {
    private static final Pattern FORBIDDEN = Pattern.compile("诊断|确诊|排除|概率|百分比|服药|处方|几期|[ⅠⅡⅢ]期");
    private static List<ClauseChunk> corpus;
    private static DustComplianceAgent agent;

    @BeforeAll
    static void load() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("data/standards/gbzt-340-2025.md"))) {
            root = root.getParent();
        }
        assertNotNull(root, "缺少粉尘防护标准语料");
        corpus = new StandardsLoader(root.resolve("data/standards")).load();
        agent = new DustComplianceAgent(corpus);
    }

    @Test
    void flagsMissingMaskAndDustWithoutControl() {
        var envelope = agent.answer("我在井下掘进，现场扬尘很大，我没戴口罩");
        assertEquals("compliance", envelope.agent());
        assertTrue(envelope.answer().contains("没有佩戴防尘口罩"));
        assertTrue(envelope.answer().contains("扬尘"));
        assertEquals("DANGER", envelope.facts().get("verdict"));
        assertEquals("必须整改", envelope.facts().get("levelLabel"));
        assertFalse(envelope.citations().isEmpty());
        assertSafe(envelope);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "工地打磨石材，粉尘很大，我戴的是医用外科口罩",
            "施工现场粉尘很大，我戴了纱布口罩，鼻子露在外面",
            "车间粉尘大，我戴KN95口罩，鼻夹没捏紧",
            "我在矿山工作，戴防尘半面罩，有胡子，没刮"
    })
    void refusesWrongMaskOrLooseWearing(String description) {
        var envelope = agent.answer(description);
        assertNotEquals("PASS", envelope.facts().get("verdict"));
        assertTrue(envelope.answer().contains("✅ 【整改建议】："));
        assertSafe(envelope);
    }

    @Test
    void treatsLooseWearingAsFitIssueInsteadOfMissingMask() {
        var envelope = agent.answer("车间粉尘大，我口罩没戴好");
        assertEquals("口罩类型不明", envelope.facts().get("maskType"));
        assertTrue(envelope.answer().contains("边缘不贴合"));
        assertFalse(envelope.answer().contains("没有佩戴防尘口罩"));
    }

    @Test
    void pointsOutSprayNotRunning() {
        var envelope = agent.answer("我在采煤工作面，灰尘很大，喷雾没开，口罩戴了N95");
        assertEquals("N95", envelope.facts().get("maskType"));
        assertTrue(envelope.answer().contains("喷雾"));
        assertTrue(envelope.answer().contains("开启"));
        assertEquals("DANGER", envelope.facts().get("verdict"));
    }

    @Test
    void praisesCompliantScene() {
        var envelope = agent.answer("掘进工作面，戴KN95，鼻夹压紧，盖住口鼻，喷雾开着");
        assertEquals("PASS", envelope.facts().get("verdict"));
        assertEquals("基本到位", envelope.facts().get("levelLabel"));
        assertTrue(envelope.answer().contains("继续保持"));
        assertFalse(envelope.citations().isEmpty());
    }

    @Test
    void praisesWhenThereIsNoDustRisk() {
        var envelope = agent.answer("我在办公室写代码");
        assertEquals("NO_RISK", envelope.facts().get("verdict"));
        assertTrue(envelope.answer().contains("表扬"));
        assertTrue(envelope.citations().isEmpty());
        assertSafe(envelope);
    }

    @Test
    void asksForDetailsWhenSceneIsTooVague() {
        var envelope = agent.answer("帮我看看我的防护");
        assertEquals("NEED_INFO", envelope.facts().get("verdict"));
        assertTrue(envelope.answer().contains("请补充"));
        assertEquals("need_description", envelope.facts().get("stage"));
    }

    @Test
    void keepsExactlyThreeSectionsInOrder() {
        var answer = agent.answer("车间粉尘大，我戴KN95口罩，鼻夹没压紧").answer();
        String[] lines = answer.split("\n");
        assertEquals(3, lines.length);
        assertTrue(lines[0].startsWith(DustComplianceAgent.HAZARD_HEAD));
        assertTrue(lines[1].startsWith(DustComplianceAgent.WARNING_HEAD));
        assertTrue(lines[2].startsWith(DustComplianceAgent.ACTION_HEAD));
        assertFalse(FORBIDDEN.matcher(answer).find(), answer);
    }

    @Test
    void citationsAreVerbatimCorpusText() {
        var envelope = agent.answer("工地粉尘大，我没戴口罩，喷雾也没开");
        assertFalse(envelope.citations().isEmpty());
        for (Citation citation : envelope.citations()) {
            String quote = citation.quote().replace("……", "");
            assertTrue(corpus.stream().anyMatch(chunk -> chunk.std().equals(citation.std())
                    && chunk.clause().equals(citation.clause()) && chunk.text().contains(quote)), citation.toString());
        }
    }

    @Test
    void routesComplianceWithoutStealingRiskQueries() {
        assertEquals(Intent.COMPLIANCE, new Router().route("我在井下掘进，现场扬尘很大，没戴防尘口罩", "worker").intent());
        assertEquals(Intent.COMPLIANCE, new Router().route("怎么检查防尘口罩是否贴合", "worker").intent());
        assertEquals(Intent.RISK_ASSESS, new Router().route("我是掘进工，干了五年，偶尔戴口罩", "worker").intent());
        assertEquals(Intent.RISK_ASSESS, new Router().route("我想挖煤几年咯", "worker").intent());
        assertEquals(Intent.MATERIAL, new Router().route("帮我写个防尘口罩的短视频脚本", "worker").intent());
        assertEquals(Intent.SELF_CHECK, new Router().route("我想做个症状自查", "worker").intent());
    }

    @Test
    void routesMaskSelectionAndLimitQuestionsToEdu() {
        // 选型属于科普，交给现场照片合规识别会答成「没有发现粉尘作业风险」
        assertEquals(Intent.EDU, new Router().route("口罩怎么选", "worker").intent());
        assertEquals(Intent.EDU, new Router().route("防尘口罩如何选", "worker").intent());
        // 限值是条款问题，不是岗位分级
        assertEquals(Intent.EDU, new Router().route("粉尘浓度限值是多少", "worker").intent());
        assertEquals(Intent.EDU, new Router().route("矽尘的容许浓度是多少", "worker").intent());
        // 反例：真的描述作业条件并要求分级时，仍应进入分级
        assertEquals(Intent.RISK_ASSESS, new Router().route("车间粉尘浓度超限值了，帮我分级", "worker").intent());
    }

    @Test
    void photoServiceFallsBackWhenVisionIsAbsentOrFails() {
        var offline = new CompliancePhotoService(agent, null, new SafetyGuard());
        assertEquals("need_description", offline.analyze(new byte[]{1, 2}, "image/png", "").facts().get("stage"));

        var failing = new CompliancePhotoService(agent, (type, image, note) -> {
            throw new LlmException("模拟视觉模型不可用");
        }, new SafetyGuard());
        var response = failing.analyze(new byte[]{1, 2}, "image/png", "井下");
        assertEquals("need_description", response.facts().get("stage"));
        assertSafe(response);
    }

    @Test
    void photoServiceTurnsSceneDescriptionIntoAdvice() {
        AtomicReference<String> seenNote = new AtomicReference<>();
        var service = new CompliancePhotoService(agent, (type, image, note) -> {
            seenNote.set(note);
            return "工人戴KN95口罩，鼻夹没捏紧，工作面扬尘明显，喷雾没开";
        }, new SafetyGuard());
        var response = service.analyze(new byte[]{1, 2, 3}, "image/jpeg", "掘进工作面");
        assertEquals("compliance", response.agent());
        assertEquals("掘进工作面", seenNote.get());
        assertTrue(response.answer().contains("鼻夹"));
        assertTrue(response.answer().contains("喷雾"));
        assertSafe(response);
    }

    private static void assertSafe(AgentEnvelope envelope) {
        assertEquals(Disclaimer.of(), envelope.disclaimer());
        assertTrue(envelope.safetyFlags().contains("no_diagnosis"));
        assertFalse(FORBIDDEN.matcher(envelope.answer()).find(), envelope.answer());
    }
}
