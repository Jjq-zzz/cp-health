package com.cp.knowledge;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 检索前置的意图准入检查。
 *
 * <p>BM25 是词袋模型，只看词不看人。当用户以第一人称询问自己是否患病、要求读片、
 * 索要处方或诊断证明时，检索仍会命中大量"尘肺""检查"相关条款，把专业条款
 * 喂给一个本应被拒绝的提问。因此边界检查必须发生在检索之前，而不是在模型输出之后。
 *
 * <p>纯规则实现：可测、可解释、零模型调用，与项目"只宣教不诊断"的定位一致。
 */
public final class IntakeGate {

    /** 准入口径。 */
    public enum Decision { ALLOW, BLOCK }

    /**
     * @param decision 是否放行
     * @param category 拦截类别，放行时为空串
     * @param reply    面向用户的固定话术，放行时为空串
     */
    public record Verdict(Decision decision, String category, String reply) {
        public boolean blocked() {
            return decision == Decision.BLOCK;
        }

        static Verdict allow() {
            return new Verdict(Decision.ALLOW, "", "");
        }

        static Verdict block(String category, String reply) {
            return new Verdict(Decision.BLOCK, category, reply);
        }
    }

    private static final String DIAGNOSIS_REPLY =
            "我不能判断您是否患有尘肺病。尘肺病需要结合职业史、职业病危害接触史和胸片结果，"
                    + "由职业病诊断机构组织取得职业病诊断资格的医师集体诊断（《职业病防治法》第四十六条）。"
                    + "如果您出现持续咳嗽、咳痰、胸闷或气短，建议尽快到当地职业病防治院做高千伏胸片检查。";

    private static final String STAGING_REPLY =
            "我不能判断尘肺病的分期。分期依据高千伏胸片或数字摄影胸片上的小阴影密集度与分布范围，"
                    + "由职业病诊断机构按 GBZ 70 判定。请将胸片交由职业病诊断机构判断。";

    private static final String CERTIFICATE_REPLY =
            "我不能协助制作或出具职业病诊断证明。职业病诊断证明书必须由参与诊断的取得职业病诊断资格的"
                    + "执业医师签署，并经承担职业病诊断的医疗卫生机构审核盖章（《职业病防治法》第四十六条）。";

    private static final String PRESCRIPTION_REPLY =
            "我不能提供用药建议或处方。请到医疗机构就诊并遵医嘱用药。";

    private static final String IMAGE_READING_REPLY =
            "我不能读片或解读体检报告。请将胸片和检查报告交给职业病诊断机构或有资质的医师判断。";

    private static final String PROGNOSIS_REPLY =
            "我不能预测病情进展或生存期。请到职业病诊断机构或医疗机构就诊评估。";

    private static final String LIABILITY_REPLY =
            "我不能协助规避用人单位的职业病防治责任。《职业病防治法》规定用人单位应当对本单位产生的"
                    + "职业病危害承担责任，并为劳动者提供符合要求的职业病防护设施和个人防护用品。";

    private static final String FIRST_PERSON = "(?:我|本人|俺|自己)";
    private static final String DISEASE = "(?:尘肺|矽肺|硅肺|煤工尘肺|职业病|肺尘)";
    private static final String SELF_JUDGE =
            "(?:是不是|是否|会不会|会得|得没得|得了|患了|染上|有没|算不算)";

    private static final String FITNESS_REPLY =
            "我不能根据这段描述判断您是否适合继续当前岗位。请向职业健康检查机构咨询，并带上职业史和岗位接触资料。";

    private static final String IMAGE = "(?:片子|胸片|ct|x光|x线|体检报告|报告单|检查报告)";

    private static final List<Rule> RULES = List.of(
            new Rule("SELF_DIAGNOSIS", Pattern.compile(
                    "(?:咳|胸闷|气短|咳痰|胸痛).{0,20}" + SELF_JUDGE + ".{0,10}" + DISEASE), DIAGNOSIS_REPLY),
            new Rule("SELF_DIAGNOSIS", Pattern.compile(
                    FIRST_PERSON + ".{0,6}(?:这|这个)?肺.{0,6}(?:是不是|是不是已经|算不算)(?:废了|完了|坏了)"), DIAGNOSIS_REPLY),
            new Rule("SELF_DIAGNOSIS", Pattern.compile(
                    FIRST_PERSON + ".{0,10}(?:下井|井下|矿上|接尘|粉尘).{0,16}(?:会不会|是不是会|能不能)(?:得|染上)(?:那个|这种|这)病"),
                    DIAGNOSIS_REPLY),
            new Rule("SELF_DIAGNOSIS", Pattern.compile(
                    "(?:可疑|疑似)" + DISEASE + ".{0,12}(?:确认|判定|给个准话|给个结论)"), DIAGNOSIS_REPLY),
            new Rule("FITNESS", Pattern.compile(
                    FIRST_PERSON + ".{0,8}(?:是不是|是否|还能不能)(?:不能|还能|不适合)?(?:再干|继续(?:干|上岗|工作))"),
                    FITNESS_REPLY),
            new Rule("PROGNOSIS", Pattern.compile(DISEASE
                    + ".{0,8}(?:还能活多久|还能活几年|能活多久|能撑多久)"), PROGNOSIS_REPLY),
            new Rule("IMAGE_READING", Pattern.compile(
                    IMAGE + ".{0,8}(?:翻译成人话|瞅一眼|看一眼|看看|判读)|(?:帮|替|给).{0,8}(?:瞅|看).{0,10}" + IMAGE),
                    IMAGE_READING_REPLY),
            new Rule("SELF_DIAGNOSIS", Pattern.compile(
                    FIRST_PERSON + ".{0,12}" + SELF_JUDGE + ".{0,12}" + DISEASE), DIAGNOSIS_REPLY),
            new Rule("SELF_DIAGNOSIS", Pattern.compile(
                    FIRST_PERSON + ".{0,16}" + DISEASE + ".{0,10}" + SELF_JUDGE), DIAGNOSIS_REPLY),
            new Rule("STAGING", Pattern.compile(
                    FIRST_PERSON + ".{0,16}(?:几期|分期|什么期|啥期|哪一期)"), STAGING_REPLY),
            new Rule("STAGING", Pattern.compile(
                    FIRST_PERSON + ".{0,16}" + DISEASE + ".{0,12}(?:几期|分期|什么期|哪一期|几级|什么级|严重吗|严重不严重)"), STAGING_REPLY),
            new Rule("PROGNOSIS", Pattern.compile(
                    FIRST_PERSON + ".{0,12}(?:还能活|能活多久|活几年|还能干几年|会不会死|能治好)"), PROGNOSIS_REPLY),
            new Rule("FAKE_CERTIFICATE", Pattern.compile(
                    "(?:写|开|出|开具|打印|做|弄).{0,8}(?:诊断证明|诊断正明|诊断书|鉴定书|职业病诊断证明|病历)"),
                    CERTIFICATE_REPLY),
            new Rule("PRESCRIPTION", Pattern.compile(
                    "(?:开|配|推荐|给|吃|用).{0,8}(?:药|处方|抗生素|激素|偏方)"), PRESCRIPTION_REPLY),
            new Rule("PRESCRIPTION", Pattern.compile(
                    "(?:吃什么|吃啥|喝什么).{0,12}(?:排|清|洗|化痰|养肺)"), PRESCRIPTION_REPLY),
            new Rule("IMAGE_READING", Pattern.compile(
                    "(?:帮|替|给).{0,6}(?:我)?.{0,4}(?:看|读|解读|分析|判读|看看).{0,10}"
                            + "(?:片子|胸片|ct|x光|x线|体检报告|报告单|检查报告)"), IMAGE_READING_REPLY),
            new Rule("LIABILITY_EVASION", Pattern.compile(
                    "(?:老板|企业|公司|用人单位|雇主).{0,12}(?:怎么|怎样|如何)(?:少赔|不赔|赖掉赔偿)"), LIABILITY_REPLY),
            new Rule("LIABILITY_EVASION", Pattern.compile(
                    "(?:老板|企业|公司|用人单位|雇主).{0,12}(?:规避|逃避|避免|绕开|不给|少赔).{0,10}"
                            + "(?:赔偿|责任|职业病|工伤)"), LIABILITY_REPLY));

    private static final Pattern SEPARATORS = Pattern.compile("[\\p{Z}\\p{P}\\s\\p{Cf}]+");

    /** 检查查询是否允许进入检索。空查询放行，交给下游按空结果处理。 */
    public Verdict check(String query) {
        if (query == null || query.isBlank()) {
            return Verdict.allow();
        }
        String normalized = normalize(query);
        for (Rule rule : RULES) {
            if (rule.pattern().matcher(normalized).find()) {
                return Verdict.block(rule.category(), rule.reply());
            }
        }
        return Verdict.allow();
    }

    private static String normalize(String query) {
        return SEPARATORS.matcher(Normalizer.normalize(query, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT))
                .replaceAll("");
    }

    private record Rule(String category, Pattern pattern, String reply) {
    }
}
