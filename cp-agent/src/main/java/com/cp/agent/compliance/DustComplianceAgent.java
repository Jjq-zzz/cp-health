package com.cp.agent.compliance;

import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.envelope.Citation;
import com.cp.common.enums.RiskLevel;
import com.cp.knowledge.CitationService;
import com.cp.knowledge.ClauseChunk;
import com.cp.knowledge.Hit;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 防尘合规智能识别：根据现场描述判断口罩类型、佩戴规范性和作业环境，给出整改建议。
 *
 * <p>纯规则实现，离线可用。图片由视觉模型先转成现场描述，再进入同一套规则，
 * 保证最终结论可解释、可测试，也不依赖模型自由发挥。
 */
public final class DustComplianceAgent {
    public static final String AGENT = "compliance";
    public static final String HAZARD_HEAD = "🔍 【隐患识别】：";
    public static final String WARNING_HEAD = "⚠️ 【风险警告】：";
    public static final String ACTION_HEAD = "✅ 【整改建议】：";

    private static final String LAW = "职业病防治法";
    private static final String GUIDE = "GBZ/T 340-2025";
    private static final String PPE_CLAUSE = "第二十二条";
    private static final String TRAIN_CLAUSE = "第三十四条";
    private static final String PPE_REQUIREMENT = "C.1";

    private static final Pattern UNMASKED = Pattern.compile(
            "(?:没|没有|未|不)(?:戴|佩戴|带)(?!好|严|紧)|摘了|摘掉|拿下|裸脸|光着脸|啥也没戴|什么都没戴");
    private static final Pattern GAUZE = Pattern.compile("纱布|棉纱|普通棉布");
    private static final Pattern MEDICAL = Pattern.compile("医用外科|医用口罩|外科口罩|一次性(?:医用)?口罩");
    private static final Pattern KN95 = Pattern.compile("(?i)kn\\s*-?\\s*95");
    private static final Pattern N95 = Pattern.compile("(?i)(?<!k)n\\s*-?\\s*95");
    private static final Pattern RESPIRATOR = Pattern.compile(
            "防尘面具|防尘面罩|防颗粒物|半面罩|全面罩|滤棉|滤盒|送风|防尘口罩|防护面罩");
    private static final Pattern GENERIC_MASK = Pattern.compile("口罩|面罩");

    private static final Pattern NOSE_CLIP_BAD = Pattern.compile(
            "鼻夹.{0,6}(?:没|未|没有|不)(?:捏|压|夹|按)|(?:没|未|没有|不)(?:捏|压|夹|按)(?:紧|好)?鼻夹");
    private static final Pattern NOSE_EXPOSED = Pattern.compile(
            "露(?:出|着)?(?:鼻|鼻孔)|鼻子.{0,4}(?:露|在外|出来)|口鼻.{0,6}(?:没|未)(?:盖|遮|罩)");
    private static final Pattern LEAK = Pattern.compile(
            "漏气|漏风|不贴合|没贴合|没贴紧|缝隙|太松|松动|不密封|密封不好|没戴好|没戴严|没戴紧|戴得不严");
    private static final Pattern BEARD = Pattern.compile("胡(?:子|须)|络腮胡|没刮脸|不刮胡子");
    private static final Pattern FIT_GOOD = Pattern.compile(
            "贴合|密封|贴紧|戴紧|压紧|捏紧|遮住口鼻|盖住口鼻|罩住口鼻");

    private static final Pattern DUST_BAD = Pattern.compile(
            "扬尘|粉尘大|灰尘大|尘土飞扬|冒灰|灰蒙蒙|飞尘|烟尘|粉尘弥漫|能见度低|灰大"
                    + "|(?:有|存在|满是|到处是).{0,4}(?:粉尘|灰尘|扬尘|尘土)");
    private static final Pattern DUST_CLEAR = Pattern.compile(
            "没有扬尘|没扬尘|无扬尘|粉尘不大|灰尘不大|不扬尘|没有粉尘|无明显粉尘|粉尘控制(?:得)?(?:好|住)");
    private static final Pattern SPRAY_BAD = Pattern.compile(
            "(?:没|未|没有|不)(?:开|开启|打开|启动|使用).{0,6}(?:喷雾|水雾|洒水|喷淋|除尘|水帘)"
                    + "|(?:喷雾|水雾|洒水|喷淋|除尘|水帘).{0,6}(?:没|未|没有)(?:开|开启|打开|启动)");
    private static final Pattern SPRAY_GOOD = Pattern.compile(
            "(?:喷雾|水雾|洒水|喷淋|除尘器|除尘设备|水帘).{0,8}(?:开着|已开|开启|运行|正常|使用中|一直在开)"
                    + "|(?:开着|已开|开启|运行).{0,6}(?:喷雾|水雾|洒水|喷淋|除尘)");

    private static final Pattern DUST_CONTEXT = Pattern.compile(
            "井下|掘进|采煤|凿岩|打眼|爆破|炮采|综采|喷浆|打磨|抛光|切割|石材|水泥|木工|施工|工地|车间"
                    + "|铸造|粉碎|搅拌|隧道|装卸|接尘|粉尘作业|石匠|矿山|矿井|矿上|煤矿|矿区|工作面|现场");
    private static final Pattern REQUEST = Pattern.compile(
            "看看|帮我看|识别|判断|检查|评估|合规|规范|有没有问题|怎么样|如何|是否");

    private static final String[] MARKS = {"一、", "二、", "三、"};

    private final Map<String, ClauseChunk> clauses;
    private final CitationService citations = new CitationService();

    public DustComplianceAgent(List<ClauseChunk> corpus) {
        this.clauses = corpus.stream().collect(Collectors.toUnmodifiableMap(
                chunk -> chunk.std() + " " + chunk.clause(), Function.identity(), (first, second) -> first));
    }

    public AgentEnvelope answer(String description) {
        String text = normalize(description);
        Scene scene = read(text);
        if (!scene.dustContext() && !scene.dustPresent()) {
            return scene.mask() == Mask.ABSENT && REQUEST.matcher(text).find() ? needDescription() : noRisk();
        }

        var identifications = new ArrayList<String>();
        var warnings = new ArrayList<String>();
        var actions = new ArrayList<String>();
        var references = new LinkedHashSet<String>();

        inspectMask(scene, identifications, warnings, actions, references);
        inspectWearing(scene, identifications, warnings, actions, references);
        inspectEnvironment(scene, identifications, warnings, actions, references);

        if (identifications.isEmpty()) {
            String good = scene.goodPoints().isEmpty()
                    ? "现场描述里没有发现明显问题" : String.join("，", scene.goodPoints());
            identifications.add(good);
            warnings.add("目前看防护基本到位，但粉尘现场不能大意，口罩要一直戴严实");
            actions.add("继续保持，开工前按鼻夹、口鼻、边缘贴合三步自查");
            actions.add("喷雾、洒水或除尘设备要一直开着，别中途关掉");
            references.add(LAW + "|" + TRAIN_CLAUSE);
            references.add(GUIDE + "|" + PPE_REQUIREMENT);
            return envelope("PASS", "基本到位", RiskLevel.LOW, scene.mask(), "result", identifications, warnings,
                    actions, references);
        }

        boolean severe = scene.mask() == Mask.NONE || scene.mask() == Mask.ABSENT
                || scene.mask() == Mask.GAUZE || scene.mask() == Mask.MEDICAL
                || (scene.dustPresent() && !scene.sprayGood()) || scene.sprayBad();
        return envelope(severe ? "DANGER" : "WARN", severe ? "必须整改" : "需要调整",
                severe ? RiskLevel.HIGH : RiskLevel.MEDIUM, scene.mask(), "result", identifications, warnings,
                actions, references);
    }

    /** 图片无法解析时的引导话术。 */
    public AgentEnvelope needDescription() {
        return envelope("NEED_INFO", "补充信息", RiskLevel.UNKNOWN, Mask.ABSENT, "need_description",
                List.of("这段描述里没有口罩类型、佩戴细节和现场扬尘情况"),
                List.of("信息不够，就没法判断防护到不到位，别拿自己的肺去赌"),
                List.of("请补充：戴的什么口罩、鼻夹压没压紧、有没有盖住口鼻、现场扬尘和喷雾情况"),
                Set.of());
    }

    private AgentEnvelope noRisk() {
        return envelope("NO_RISK", "无粉尘风险", RiskLevel.LOW, Mask.ABSENT, "result",
                List.of("没有发现粉尘作业风险"),
                List.of("你这里不是粉尘作业环境，暂时不用为粉尘防护担心"),
                List.of("防护意识值得表扬，继续保持",
                        "如果以后调到粉尘岗位，记得先领防尘口罩，压紧鼻夹再上岗"),
                Set.of());
    }

    private void inspectMask(Scene scene, List<String> identifications, List<String> warnings,
                             List<String> actions, Set<String> references) {
        switch (scene.mask()) {
            case NONE -> {
                identifications.add("你没有佩戴防尘口罩");
                warnings.add("粉尘会直接吸进肺里，长时间接触会增加得尘肺病的风险");
                actions.add("立刻停下，找班组长领取防颗粒物口罩或半面罩，戴好再回岗位");
                references.add(LAW + "|" + PPE_CLAUSE);
                references.add(GUIDE + "|" + PPE_REQUIREMENT);
            }
            case ABSENT -> {
                identifications.add("描述里没提口罩，先按最不利情况处理");
                warnings.add("在粉尘环境里不戴或戴不好防尘口罩，粉尘就会一路进到肺里");
                actions.add("先确认自己戴的是不是防颗粒物口罩，没戴就马上戴上");
                references.add(LAW + "|" + PPE_CLAUSE);
                references.add(GUIDE + "|" + PPE_REQUIREMENT);
            }
            case GAUZE -> {
                identifications.add("你戴的是纱布口罩，挡不住细粉尘");
                warnings.add("纱布口罩孔隙大，细粉尘照样穿过去，戴了也起不到防尘作用");
                actions.add("换成防颗粒物口罩或可更换滤棉的半面罩");
                references.add(LAW + "|" + PPE_CLAUSE);
                references.add(GUIDE + "|" + PPE_REQUIREMENT);
            }
            case MEDICAL -> {
                identifications.add("你戴的是医用外科口罩，不能当防尘口罩用");
                warnings.add("医用口罩边缘不密封，粉尘会从缝隙里被吸进去");
                actions.add("换成符合防尘要求的防颗粒物口罩或半面罩");
                references.add(LAW + "|" + PPE_CLAUSE);
                references.add(GUIDE + "|" + PPE_REQUIREMENT);
            }
            case UNCLEAR -> {
                identifications.add("你只说了戴口罩，看不出是不是防尘型");
                warnings.add("普通口罩防不住细粉尘，型号不对等于没戴");
                actions.add("确认口罩上有防颗粒物标识，拿不准就换半面罩");
                references.add(GUIDE + "|" + PPE_REQUIREMENT);
            }
            default -> {
                // KN95、N95 与专业防尘面罩类型基本对路，问题留给佩戴规范性检查。
            }
        }
    }

    private void inspectWearing(Scene scene, List<String> identifications, List<String> warnings,
                                List<String> actions, Set<String> references) {
        boolean suitable = scene.mask() == Mask.KN95 || scene.mask() == Mask.N95
                || scene.mask() == Mask.RESPIRATOR;
        if (scene.noseClipBad()) {
            identifications.add("鼻夹没有压紧");
            warnings.add("鼻梁两侧漏气，粉尘会顺着缝往里钻");
            actions.add("双手食指压住鼻夹，向两边抹平，再检查有没有漏气");
            references.add(LAW + "|" + TRAIN_CLAUSE);
        }
        if (scene.noseExposed()) {
            identifications.add("鼻子露在口罩外面");
            warnings.add("鼻子露着，呼吸时粉尘直接进去，防护等于白做");
            actions.add("把口罩上沿拉到鼻梁上方，完全盖住口鼻和下巴");
            references.add(LAW + "|" + TRAIN_CLAUSE);
        }
        if (scene.leak()) {
            identifications.add("口罩边缘不贴合、有漏气");
            warnings.add("边缘一漏气，粉尘就从缝隙里被吸进肺里");
            actions.add("调整头带松紧，做一次密合检查；还漏就换型号");
            references.add(LAW + "|" + TRAIN_CLAUSE);
        }
        if (scene.beard()) {
            identifications.add("胡须把口罩边缘顶起来了");
            warnings.add("胡子会让口罩密封不住，漏气还不容易被发现");
            actions.add("刮净胡须，或改用不靠面部密封的送风式防护");
            references.add(LAW + "|" + TRAIN_CLAUSE);
        }
        if (suitable && !scene.wearingIssue() && !scene.fitGood()) {
            identifications.add("你戴的是" + scene.mask().label() + "，类型基本对路，但看不到鼻夹和边缘贴合情况");
            warnings.add("型号对了不代表戴严实，漏一点缝粉尘就能进去");
            actions.add("按鼻夹压紧、口鼻盖住、边缘贴合三步自查一遍");
            references.add(LAW + "|" + TRAIN_CLAUSE);
        }
        if (suitable && !scene.wearingIssue()) {
            scene.goodPoints().add("口罩类型基本对路（" + scene.mask().label() + "）");
        }
    }

    private void inspectEnvironment(Scene scene, List<String> identifications, List<String> warnings,
                                    List<String> actions, Set<String> references) {
        if (scene.dustPresent() && !scene.sprayGood()) {
            identifications.add(scene.sprayBad() ? "现场有明显扬尘，喷雾或洒水没有开启" : "现场有明显扬尘，降尘措施没看到");
            warnings.add("光靠口罩顶不住，粉尘浓度高了，吸进去的量还是在增加");
            actions.add("一级预防先降尘：马上开启喷雾、洒水或除尘设备；降不下来就先停工");
            references.add(LAW + "|" + PPE_CLAUSE);
        } else if (scene.sprayBad()) {
            identifications.add("喷雾或洒水没有开启");
            warnings.add("降尘没开，现场粉尘会越积越多，口罩负担也更重");
            actions.add("一级预防先降尘：先把喷雾、洒水或除尘设备打开再作业");
            references.add(LAW + "|" + PPE_CLAUSE);
        } else if (scene.dustPresent()) {
            scene.goodPoints().add("降尘措施已开启");
        } else if (scene.sprayGood()) {
            scene.goodPoints().add("降尘措施已开启");
        }
    }

    private AgentEnvelope envelope(String verdict, String levelLabel, RiskLevel riskLevel, Mask mask, String stage,
                                   List<String> identifications, List<String> warnings, List<String> actions,
                                   Set<String> references) {
        String answer = HAZARD_HEAD + sentence(String.join("；", identifications)) + "\n"
                + WARNING_HEAD + sentence(String.join("；", warnings)) + "\n"
                + ACTION_HEAD + actionText(actions);
        return new AgentEnvelope(AGENT, answer, citations(references), List.of(), riskLevel, Disclaimer.of(),
                List.of("no_diagnosis"), Map.of("stage", stage, "verdict", verdict, "levelLabel", levelLabel,
                "maskType", mask.label()));
    }

    private List<Citation> citations(Set<String> references) {
        return references.stream().map(reference -> {
            String[] parts = reference.split("\\|", 2);
            ClauseChunk chunk = clauses.get(parts[0] + " " + parts[1]);
            return chunk == null ? null : citations.toCitation(new Hit(chunk, 0));
        }).filter(java.util.Objects::nonNull).limit(3).toList();
    }

    private static String sentence(String text) {
        return text.replaceAll("[。；;\\s]+$", "") + "。";
    }

    private static String actionText(List<String> actions) {
        List<String> unique = actions.stream().distinct().limit(MARKS.length).toList();
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < unique.size(); index++) {
            if (index > 0) {
                text.append(' ');
            }
            text.append(MARKS[index]).append(unique.get(index));
        }
        return text.toString();
    }

    private static Scene read(String text) {
        Mask mask = mask(text);
        return new Scene(mask,
                DUST_CONTEXT.matcher(text).find(),
                DUST_BAD.matcher(text).find() && !DUST_CLEAR.matcher(text).find(),
                SPRAY_BAD.matcher(text).find(),
                SPRAY_GOOD.matcher(text).find(),
                NOSE_CLIP_BAD.matcher(text).find(),
                NOSE_EXPOSED.matcher(text).find(),
                LEAK.matcher(text).find(),
                BEARD.matcher(text).find(),
                FIT_GOOD.matcher(text).find(),
                new ArrayList<>());
    }

    private static Mask mask(String text) {
        if (UNMASKED.matcher(text).find()) {
            return Mask.NONE;
        }
        if (GAUZE.matcher(text).find()) {
            return Mask.GAUZE;
        }
        if (MEDICAL.matcher(text).find()) {
            return Mask.MEDICAL;
        }
        if (KN95.matcher(text).find()) {
            return Mask.KN95;
        }
        if (N95.matcher(text).find()) {
            return Mask.N95;
        }
        if (RESPIRATOR.matcher(text).find()) {
            return Mask.RESPIRATOR;
        }
        return GENERIC_MASK.matcher(text).find() ? Mask.UNCLEAR : Mask.ABSENT;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
    }

    private enum Mask {
        NONE("未佩戴"),
        GAUZE("纱布口罩"),
        MEDICAL("医用口罩"),
        KN95("KN95"),
        N95("N95"),
        RESPIRATOR("防尘面罩"),
        UNCLEAR("口罩类型不明"),
        ABSENT("未提及口罩");

        private final String label;

        Mask(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    private record Scene(Mask mask, boolean dustContext, boolean dustPresent, boolean sprayBad,
                         boolean sprayGood, boolean noseClipBad, boolean noseExposed, boolean leak,
                         boolean beard, boolean fitGood, List<String> goodPoints) {
        boolean wearingIssue() {
            return noseClipBad || noseExposed || leak || beard;
        }
    }
}
