package com.cp.agent.edu;

import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmException;
import com.cp.agent.llm.PromptResource;
import com.cp.agent.safety.SafetyGuard;
import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.envelope.Citation;
import com.cp.common.enums.RiskLevel;
import com.cp.knowledge.CitationService;
import com.cp.knowledge.SafeRetriever;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class EduAgent {
    private static final Pattern POPULATION_STATISTICS = Pattern.compile(
            "全国|全球|全省|全市|统计|患病率|发病率|多少(?:个)?(?:患者|人|病例)|患病人数|病例数");
    private static final Pattern UNSAFE_EXCERPT = Pattern.compile(
            "确诊|排除|疑似尘肺|可疑尘肺|建议按尘肺处理|概率|可能性为|患病的风险|初筛结果|筛查结论|服用|用药|痊愈|包好|保证治好|你患有|[一二三123ⅠⅡⅢ]期");
    private final SafeRetriever retriever;
    private final LlmClient client;
    private final String prompt;
    private final CitationService citations = new CitationService();

    public EduAgent(SafeRetriever retriever, LlmClient client) {
        this.retriever = retriever;
        this.client = client;
        this.prompt = client == null ? null : PromptResource.load("edu-focus.md");
    }

    public AgentEnvelope answer(String question) {
        var level = PreventionLevel.classify(question);
        var hits = retriever.search(queryFor(question), 5).stream()
                // 当前 A.10 摘录与正式发布文本措辞不一致，暂不用于科普引用。
                .filter(hit -> !("GBZ 188-2025".equals(hit.chunk().std()) && "A.10".equals(hit.chunk().clause())
                        && hit.chunk().text().contains("按较短的检查周期执行")))
                .toList();
        var evidence = citations.toCitations(hits);
        if (evidence.isEmpty() || POPULATION_STATISTICS.matcher(question == null ? "" : question).find()) {
            return refusal(level);
        }

        // 正文只使用引用中完整且适合宣教的句子，模型仅决定优先解释哪条。
        var excerpts = evidence.stream().map(EduAgent::excerpt).filter(text -> !text.isBlank()).toList();
        if (excerpts.isEmpty()) {
            return refusal(level);
        }
        String takeaway = switch (level) {
            case PRIMARY -> "先想办法从源头减少粉尘，再结合岗位要求做好防护。";
            case SECONDARY -> "有粉尘接触的工人应按岗位要求参加职业健康检查，便于早发现健康问题。";
            case TERTIARY -> "关注后续随访、康复和生活支持，具体安排请与医生讨论。";
            case UNKNOWN -> "可以把下面的条款与自己的作业情况对照，核对适用范围。";
        };
        String selected = excerpts.get(focus(question, excerpts));
        String plain = selected.substring(selected.indexOf('：') + 1)
                .replace("用人单位", "所在单位").replace("劳动者", "工人")
                .replace("在岗期间", "在岗时").replace("职业健康监护", "职业健康检查和跟踪");
        return envelope(level, takeaway + "\n通俗说明：" + plain + "\n相关条款摘录：" + selected,
                evidence, List.of("no_diagnosis"));
    }

    private int focus(String question, List<String> excerpts) {
        if (client != null) {
            try {
                String result = client.complete(prompt, question + "\n候选条款摘录：\n" + String.join("\n", excerpts));
                SafetyGuard.requireSafeModelOutput(result);
                if (result != null && result.strip().matches("[1-3]")) {
                    int index = Integer.parseInt(result.strip()) - 1;
                    if (index < excerpts.size()) {
                        return index;
                    }
                }
            } catch (LlmException exception) {
                org.slf4j.LoggerFactory.getLogger(EduAgent.class).warn("科普模型不可用，回退条款模板");
            }
        }
        return 0;
    }

    private static String queryFor(String question) {
        if (question != null && question.strip().matches("(?:请问)?(?:什么是|解释一下)?二级预防(?:是什么|是啥)?[？?。]?")) {
            return "职业健康监护 职业健康检查 检查周期";
        }
        return question;
    }

    private static String excerpt(Citation citation) {
        String text = java.util.Arrays.stream(citation.quote().split("(?<=[。；！？\\n])"))
                .map(String::strip).filter(part -> !part.isBlank() && !part.endsWith("……")
                        && !UNSAFE_EXCERPT.matcher(part).find())
                .findFirst().orElse("");
        return text.isBlank() ? "" : "《" + citation.std() + "》" + citation.clause() + "：" + text;
    }

    private static AgentEnvelope refusal(PreventionLevel level) {
        return envelope(level, "现有资料未覆盖该问题。您可以询问粉尘接触限值、体检周期、防护用品或职业卫生法条。",
                List.of(), List.of("no_citation", "no_diagnosis"));
    }

    private static AgentEnvelope envelope(PreventionLevel level, String answer, List<Citation> citations,
                                          List<String> flags) {
        return new AgentEnvelope("edu", answer, citations, List.of(), RiskLevel.UNKNOWN, Disclaimer.of(), flags,
                Map.of("level", level.name(), "levelLabel", level.label()));
    }
}
