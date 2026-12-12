package com.cp.agent;

import com.cp.agent.group.GroupReportAgent;
import com.cp.agent.router.Router;
import com.cp.common.constant.Disclaimer;
import com.cp.common.enums.Intent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GroupReportAgentTest {
    private static final String FULL = "我们矿上120人，掘进工40人，采煤工50人，运输工30人，"
            + "每天接触粉尘8小时，平均工龄6年，口罩佩戴率60%，最近干咳15人，胸闷3人。";
    private final GroupReportAgent agent = new GroupReportAgent();

    @Test
    void generatesFourSectionReportFromText() {
        var result = agent.respond(FULL, GroupReportAgent.Data.empty());
        var envelope = result.envelope();

        assertEquals("group", envelope.agent());
        assertEquals(Disclaimer.of(), envelope.disclaimer());
        assertTrue(envelope.safetyFlags().contains("no_diagnosis"));
        for (String section : new String[]{"📈 【数据概览】", "🚨 【风险预警】", "🛡️ 【干预建议】", "📋 【下一步计划】"}) {
            assertTrue(envelope.answer().contains(section), section);
        }
        assertTrue(envelope.answer().contains("120 人"));
        assertTrue(envelope.answer().contains("75%"));
        assertTrue(envelope.answer().contains("60%"));
        assertTrue(envelope.answer().contains("干咳"));
        assertTrue(envelope.answer().contains("高千伏胸片"));
        assertFalse(envelope.answer().contains("确诊"));

        assertEquals("120", envelope.facts().get("total"));
        assertEquals("true", envelope.facts().get("dataComplete"));
        assertEquals("true", envelope.facts().get("consistent"));
        assertEquals("group_risk", envelope.facts().get("reportType"));
        assertEquals("15", envelope.facts().get("symptomMax"));
        assertFalse(envelope.facts().containsKey("missing"));
    }

    @Test
    void incompleteDataListsDimensionsToCollect() {
        var result = agent.respond("我们班组想做个群体职业健康风险评估", GroupReportAgent.Data.empty());
        var answer = result.envelope().answer();

        assertTrue(answer.contains("📌 数据补充提示"));
        assertTrue(answer.contains("总人数"));
        assertTrue(answer.contains("岗位分布"));
        assertTrue(answer.contains("每日粉尘暴露时长"));
        assertTrue(answer.contains("平均接尘工龄"));
        assertTrue(answer.contains("防尘口罩佩戴率"));
        assertTrue(answer.contains("症状反馈人数"));
        assertEquals("false", result.envelope().facts().get("dataComplete"));
        assertTrue(result.envelope().facts().containsKey("missing"));
        // 缺数据时不得凭空给出防护参考线等数值结论。
        assertFalse(answer.contains("80%"));
        assertFalse(answer.contains("75%"));
    }

    @Test
    void parsesStructuredJsonAndFractionMaskRate() {
        String json = "{\"total\":80,\"jobs\":{\"掘进工\":30,\"运输工\":50},\"exposureHours\":8,"
                + "\"averageYears\":6,\"maskRate\":0.55,\"symptoms\":{\"干咳\":4},\"dustType\":\"煤尘\"}";
        var result = agent.respond(json, GroupReportAgent.Data.empty());

        assertEquals(80, result.data().total());
        assertEquals(30, result.data().jobs().get("掘进工"));
        assertEquals(55.0, result.data().maskRate());
        assertTrue(result.data().missing().isEmpty());
        assertEquals("55", result.envelope().facts().get("maskRate"));
        assertTrue(result.envelope().answer().contains("煤尘"));
    }

    @Test
    void convertsMaskWearerCountToRate() {
        var result = agent.respond("车间100人，戴口罩70人", GroupReportAgent.Data.empty());

        assertEquals(70.0, result.data().maskRate());
        assertTrue(result.envelope().answer().contains("70%"));
    }

    @Test
    void flagsInconsistentJobTotals() {
        var result = agent.respond("班组100人，掘进工60人，采煤工50人", GroupReportAgent.Data.empty());

        assertEquals("false", result.envelope().facts().get("consistent"));
        assertTrue(result.envelope().answer().contains("超过总人数"));
    }

    @Test
    void mergesFollowUpDataIntoPreviousReport() {
        var first = agent.respond("我们班组有60人", GroupReportAgent.Data.empty());
        assertTrue(first.data().missing().contains("岗位分布（各岗位人数）"));

        var second = agent.respond("掘进工20人，采煤工10人，每天接触粉尘8小时，平均工龄6年，口罩佩戴率60%，干咳5人",
                first.data());
        assertEquals(60, second.data().total());
        assertEquals(60.0, second.data().maskRate());
        assertTrue(second.data().missing().isEmpty());
        assertTrue(second.envelope().answer().contains("5 人"));
    }

    @Test
    void routesGroupAndKeepsIndividualRiskApart() {
        assertEquals(Intent.GROUP_REPORT, new Router().route(FULL, "worker").intent());
        assertEquals(Intent.GROUP_REPORT, new Router().route("班组60人，口罩佩戴率50%", "worker").intent());
        assertEquals(Intent.RISK_ASSESS, new Router().route("我是掘进工，干了五年", "worker").intent());
    }
}
