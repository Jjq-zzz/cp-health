package com.cp.agent.router;

import com.cp.agent.edu.PreventionLevel;
import com.cp.agent.training.TrainingAgent;
import com.cp.agent.selfcheck.SelfCheckAgent;
import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmException;
import com.cp.agent.llm.PromptResource;
import com.cp.agent.safety.SafetyGuard;
import com.cp.common.enums.Intent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.regex.Pattern;

public final class Router {
    private static final Logger LOGGER = LoggerFactory.getLogger(Router.class);
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern STUDENT = Pattern.compile("我是.{0,5}(?:学生|学员|研究生)|我(?:在|刚)上学");
    private static final Pattern WORKER = Pattern.compile("我(?:是|当|做).{0,6}(?:工人|掘进工|凿岩工|采煤工|矿工)|我们车间|我的岗位|我在.{0,6}(?:矿|井下|车间)");
    private static final List<RouteRule> RULES = List.of(
            new RouteRule(Intent.GROUP_REPORT, "(?:群体|人群)(?:健康|风险|评估|分析|监测|报告)"
                    + "|(?:班组|车间|矿上|厂里|全厂|队里|工区|项目部)(?:.{0,6})?\\d{1,6}\\s*(?:名|位)?\\s*(?:人|工人|员工|职工)"
                    + "|\\d{1,6}\\s*(?:名|位)?\\s*(?:工人|员工|职工).{0,12}(?:症状|口罩|工龄|粉尘)"
                    + "|(?:职业健康|公共卫生).{0,6}(?:监测|分析|评估).{0,2}报告"
                    + "|(?:汇总|统计).{0,4}(?:分析|报告|数据)"
                    + "|\\\"(?:total|jobs|maskRate|symptoms)\\\"\\s*:"),
            new RouteRule(Intent.MATERIAL, "短视频|脚本|海报|顺口溜|班前会|宣传文案|宣教材料|宣教物料|宣传物料|生成物料"),
            new RouteRule(Intent.SELF_CHECK, "自查|自测|自我检查"),
            new RouteRule(Intent.TRAINING, "培训|考试|考核|题库"),
            new RouteRule(Intent.COMPLIANCE, "鼻夹|面罩|防尘面具|防颗粒物|纱布口罩|医用外科|医用口罩|一次性口罩"
                    + "|(?i:kn\\s*-?\\s*95)|(?i:(?<!k)n\\s*-?\\s*95)"
                    + "|扬尘|喷雾|洒水|除尘器|降尘|水帘"
                    + "|(?:没|未|不)(?:戴|佩戴)口罩|口罩.{0,6}(?:漏气|贴合|鼻夹|规范|对不对|戴没戴)"
                    + "|(?:看看|帮我看|识别|判断|检查|评估).{0,8}(?:口罩|防护|面罩|现场)"),
            new RouteRule(Intent.EDU, "(?:多久|多长时间|每隔多久|多长间隔).{0,8}(?:查|检)|体检周期|检查周期|科普|什么是|如何防护|怎么防护"
                    + "|(?:如何|怎么|怎样)预防"
                    + "|(?:限值|容许浓度|标准值).{0,6}(?:多少|是什么|是啥|几)|(?:多少|什么).{0,4}(?:限值|容许浓度|标准值)"),
            new RouteRule(Intent.RISK_ASSESS, "岗位(?:.{0,4})(?:风险|危害|分级)|粉尘(?:.{0,4})(?:风险|分级|浓度|测得|测的是)|矽尘作业|煤尘作业|掘进工|凿岩工|采煤工|挖煤|挖炭|炮采|综采|实测浓度|(?i:c[\\s_-]*twa)"),
            new RouteRule(Intent.CHITCHAT, "^\\s*(?:你好|您好|嗨|谢谢|再见)[!！。\\s]*$"));

    private final LlmClient client;
    private final String prompt;

    public Router() {
        this(null);
    }

    public Router(LlmClient client) {
        this.client = client;
        this.prompt = client == null ? null : PromptResource.load("route.md");
    }

    public RouteResult route(String userInput, String role) {
        String text = userInput == null ? "" : userInput;
        String resolvedRole = resolveRole(text, role);
        if (TrainingAgent.looksLikeAnswer(text) || text.strip().matches("开始答题|继续答题|重新答题")) {
            return new RouteResult(Intent.TRAINING, resolvedRole, 1, "命中培训答题格式");
        }
        if (SelfCheckAgent.looksLikeAnswers(text)) {
            return new RouteResult(Intent.SELF_CHECK, resolvedRole, 1, "命中自查答题格式");
        }
        for (RouteRule rule : RULES) {
            if (rule.pattern().matcher(text).find()) {
                return new RouteResult(rule.intent(), resolvedRole, 1, "命中意图规则");
            }
        }
        if (PreventionLevel.classify(text) != PreventionLevel.UNKNOWN
                || text.matches(".*尘肺.*(?:患者|病例|患病率|发病率).*")) {
            return new RouteResult(Intent.EDU, resolvedRole, 1, "命中职业健康科普主题");
        }
        if (client != null && !text.isBlank()) {
            try {
                String response = client.complete(prompt, text);
                SafetyGuard.requireSafeModelOutput(response);
                if (response != null && !response.isBlank()) {
                    var data = JSON.readTree(response);
                    if (data.isObject() && data.size() == 1 && data.path("intent").isTextual()) {
                        Intent intent = Intent.valueOf(data.path("intent").asText());
                        return new RouteResult(intent, resolvedRole, 0.6, "模型补充分类");
                    }
                }
                LOGGER.warn("模型未返回有效意图，使用未知意图");
            } catch (LlmException | JsonProcessingException | IllegalArgumentException exception) {
                LOGGER.warn("模型意图分类失败，使用未知意图（{}）", exception.getClass().getSimpleName());
            }
        }
        return new RouteResult(Intent.UNKNOWN, resolvedRole, 0, "意图不明确");
    }

    private static String resolveRole(String text, String role) {
        if ("worker".equals(role) || "student".equals(role)) {
            return role;
        }
        boolean student = STUDENT.matcher(text).find();
        boolean worker = WORKER.matcher(text).find();
        return student == worker ? "unknown" : student ? "student" : "worker";
    }

    private record RouteRule(Intent intent, Pattern pattern) {
        private RouteRule(Intent intent, String regex) {
            this(intent, Pattern.compile(regex));
        }
    }
}
