package com.cp.agent.group;

import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.RiskLevel;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 群体职业健康数据分析：把用户提供的班组数据汇总为公共卫生监测报告。
 *
 * <p>报告只做群体层面的数据汇总与干预建议，不针对个人给出医学结论。</p>
 */
public final class GroupReportAgent {
    public static final String AGENT = "group";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    /** 以下阈值仅为班组管理的内部参考线，不是职业卫生标准限值。 */
    private static final int MASK_REFERENCE_PERCENT = 80;
    private static final double SYMPTOM_REFERENCE_RATE = 3.0;
    private static final int SYMPTOM_REFERENCE_COUNT = 3;
    private static final double HIGH_RISK_REFERENCE_RATE = 30.0;
    private static final double LONG_YEARS_REFERENCE = 5;
    private static final double LONG_HOURS_REFERENCE = 8;

    private static final String NUMBER = "[0-9零〇一二两三四五六七八九十百千]{1,9}(?:\\.[0-9]{1,2})?";
    private static final String SEP = "\\s*(?:[:：=]\\s*)?(?:大约|大概|约为|约|是|为|达到|只有|仅|共|计|有)?\\s*";
    private static final String UNIT = "(?:(?:名|位|个)\\s*(?:人|工人|员工|职工)?|(?:人|工人|员工|职工))";
    private static final String JOBS = "掘进工|凿岩工|采煤工|炮采工|综采工|喷浆工|打磨工|切割工|装载工"
            + "|运输工|维修工|电焊工|瓦检工|通风工|破碎工|筛分工|其他岗位|其他工种"
            + "|掘进|凿岩|采煤|炮采|综采|喷浆|打磨|切割|装载|运输|维修|电焊|瓦检|通风|破碎|筛分";
    private static final String SYMPTOMS = "干咳|咳嗽|咳痰|胸闷|气短|呼吸困难|胸痛|喘息|乏力|咽痛";

    private static final Pattern TOTAL = Pattern.compile(
            "(?:职工总数|员工总数|总人数|合计|总共|一共|共有|共计|共)" + SEP
                    + "(" + NUMBER + ")\\s*(?:名|位|个)?\\s*(?:人|工人|员工|职工)?");
    private static final Pattern TOTAL_WITH_PLACE = Pattern.compile(
            "(?:矿上|车间|班组|厂里|全厂|队里|工区|项目部)" + SEP + "(" + NUMBER + ")\\s*" + UNIT);
    private static final Pattern JOB_A = Pattern.compile("(" + JOBS + ")" + SEP + "(" + NUMBER + ")\\s*" + UNIT);
    private static final Pattern JOB_B = Pattern.compile("(" + NUMBER + ")\\s*(?:名|位|个)\\s*(" + JOBS + ")");
    private static final Pattern MASK_RATE = Pattern.compile(
            "(?:防尘|防护)?\\s*口罩\\s*(?:的)?\\s*(?:规范)?\\s*(?:佩戴率|佩戴比例|使用率|依从率)" + SEP
                    + "(" + NUMBER + ")\\s*%");
    private static final Pattern MASK_PERCENT_IN_TEXT = Pattern.compile(
            "百分之\\s*(" + NUMBER + ")[^。；;\\n]{0,12}(?:佩戴|戴|使用)(?:防尘|防护)?\\s*口罩");
    private static final Pattern MASK_COUNT = Pattern.compile(
            "(?<![未不])(?:规范)?(?:佩戴|戴|使用)(?:防尘|防护)?\\s*口罩(?:的)?" + SEP
                    + "(" + NUMBER + ")\\s*" + UNIT);
    private static final Pattern NO_MASK_COUNT = Pattern.compile(
            "未\\s*(?:佩戴|戴|使用)(?:防尘|防护)?\\s*口罩(?:的)?" + SEP + "(" + NUMBER + ")\\s*" + UNIT);
    private static final Pattern EXPOSURE_DAILY = Pattern.compile(
            "(?:每天|每日|每班|一天|日均)\\s*(?:接触|暴露|工作|作业)?" + SEP
                    + "(?:在)?\\s*(?:粉尘|矽尘|硅尘|煤尘|电焊烟尘)?\\s*(?:中|环境)?\\s*"
                    + "(" + NUMBER + ")\\s*(?:个)?\\s*(?:小时|h|H)");
    private static final Pattern EXPOSURE_TOTAL = Pattern.compile(
            "(?:接触粉尘|粉尘暴露)" + SEP + "(" + NUMBER + ")\\s*(?:个)?\\s*(?:小时|h|H)");
    private static final Pattern YEARS = Pattern.compile(
            "(?:平均)?\\s*(?:接尘)?\\s*(?:工龄|接触粉尘(?:的时间|时间|年限)?|接触年限|从业年限)" + SEP
                    + "(" + NUMBER + ")\\s*年");
    private static final Pattern SYMPTOM_A = Pattern.compile(
            "(" + SYMPTOMS + ")\\s*(?:的)?" + SEP + "(" + NUMBER + ")\\s*" + UNIT);
    private static final Pattern SYMPTOM_B = Pattern.compile(
            "(" + NUMBER + ")\\s*" + UNIT + "\\s*(?:出现|有|反映|报告|诉|伴)?\\s*(?:了)?\\s*(" + SYMPTOMS + ")");
    private static final Pattern DUST_TYPE = Pattern.compile(
            "矽尘|硅尘|煤尘|水泥粉尘|电焊烟尘|石棉粉尘|其他粉尘|混合粉尘");
    private static final Pattern HIGH_RISK_JOB = Pattern.compile(
            "掘进|凿岩|采煤|炮采|综采|喷浆|打磨|切割|装载|破碎|筛分");

    private static final List<String> JSON_KEYS = List.of("total", "总人数", "人数", "jobs", "岗位", "岗位分布",
            "exposureHours", "每日暴露小时", "暴露时长", "averageYears", "平均工龄", "平均接尘工龄",
            "maskRate", "口罩佩戴率", "symptoms", "症状", "dustType", "粉尘类型");

    public Result respond(String input, Data previous) {
        Data base = previous == null ? Data.empty() : previous;
        String text = input == null ? "" : Normalizer.normalize(input.strip(), Normalizer.Form.NFKC);
        Data parsed = text.startsWith("{") ? fromJson(text, base) : null;
        Data data = parsed != null ? parsed : merge(base, fromText(text));
        return new Result(envelope(data), data);
    }

    public AgentEnvelope envelope(Data data) {
        boolean consistent = data.consistent();
        List<String> missing = data.missing();
        int jobSum = data.jobs().values().stream().mapToInt(Integer::intValue).sum();
        Integer highRiskCount = highRiskCount(data.jobs());
        Double highRiskRate = data.total() == null || !consistent || highRiskCount == null
                ? null : highRiskCount * 100.0 / data.total();

        StringBuilder answer = new StringBuilder("群体职业健康风险评估报告\n\n");
        answer.append("📈 【数据概览】\n");
        answer.append("- 总人数：").append(data.total() == null ? "待补充" : data.total() + " 人").append('\n');
        answer.append("- 高危工种占比：").append(highRiskLine(data, highRiskCount, highRiskRate)).append('\n');
        answer.append("- 主要暴露时长：").append(exposureLine(data)).append('\n');
        if (data.dustType() != null) {
            answer.append("- 粉尘类型：").append(data.dustType()).append('\n');
        }
        answer.append("- 防尘口罩佩戴率：")
                .append(data.maskRate() == null ? "待补充" : percent(data.maskRate())).append('\n');
        appendJobTable(answer, data, consistent);

        answer.append("\n🚨 【风险预警】\n");
        appendWarnings(answer, data, consistent, jobSum, highRiskRate, missing);

        answer.append("\n🛡️ 【干预建议】\n");
        answer.append("- 工程控制：优先采用湿式作业、密闭尘源、局部排风除尘，并定期清理积尘，减少作业场所粉尘扩散。\n");
        answer.append("- 个体防护：为接尘岗位配发合适的防尘口罩，开展佩戴密合性检查，班前会抽查佩戴情况，把佩戴率纳入班组日常管理。\n");
        answer.append("- 管理措施：对高暴露岗位实行轮岗，缩短单人累计接尘时间；设置粉尘危害警示标识和告知卡，明确症状报告渠道。\n");
        answer.append("- 培训与监护：开展班前会专项培训，覆盖粉尘危害、防护用品使用和症状报告流程；建立并更新职业健康监护档案。\n");

        answer.append("\n📋 【下一步计划】\n");
        answer.append("- 重点体检人群：接触粉尘满 5 年且报告干咳、胸闷等症状的人员，建议安排到有资质的职业健康检查机构进行高千伏胸片等检查。\n");
        answer.append("- 全部接尘人员：按岗位安排职业健康检查，并更新职业健康监护档案。\n");
        answer.append("- 已报告症状人员：尽快到医疗机构就诊，就诊时主动说明粉尘接触史。\n");
        answer.append("- 新入职或转岗人员：安排岗前职业健康检查，未完成前不安排高粉尘岗位作业。\n");
        answer.append("- 数据补齐：按缺失维度补充班组级监测数据，建议每月汇总一次岗位、防护和症状信息。\n");

        if (!missing.isEmpty()) {
            answer.append("\n📌 数据补充提示\n");
            answer.append("以下维度缺失或无法识别，建议补充后重新生成报告：")
                    .append(String.join("、", missing)).append("。\n");
            answer.append("可按“总人数、各岗位人数、每日暴露小时、平均接尘工龄、口罩佩戴率、症状人数”的顺序补充。\n");
        }
        answer.append("\n说明：本报告基于用户提供的数据做群体层面汇总，用于职业健康宣教与监测参考，不能替代个人医学诊断。\n");

        var facts = new LinkedHashMap<String, String>();
        facts.put("reportType", "group_risk");
        facts.put("dataComplete", Boolean.toString(missing.isEmpty()));
        facts.put("consistent", Boolean.toString(consistent));
        if (data.total() != null) facts.put("total", Integer.toString(data.total()));
        if (highRiskRate != null) facts.put("highRiskRatio", decimal(highRiskRate));
        if (data.maskRate() != null) facts.put("maskRate", decimal(data.maskRate()));
        if (!data.symptoms().isEmpty()) {
            facts.put("symptomMax", Integer.toString(data.symptoms().values().stream()
                    .mapToInt(Integer::intValue).max().orElse(0)));
        }
        if (!missing.isEmpty()) facts.put("missing", String.join(",", missing));
        return new AgentEnvelope(AGENT, answer.toString(), List.of(), List.of(), RiskLevel.UNKNOWN,
                Disclaimer.of(), List.of("no_diagnosis", "group_statistics"), Map.copyOf(facts));
    }

    private static void appendJobTable(StringBuilder answer, Data data, boolean consistent) {
        if (data.jobs().isEmpty()) {
            return;
        }
        answer.append("\n| 岗位 | 人数 | 占比 |\n| --- | ---: | ---: |\n");
        for (var entry : data.jobs().entrySet()) {
            answer.append("| ").append(entry.getKey()).append(" | ").append(entry.getValue()).append(" | ")
                    .append(ratio(entry.getValue(), data.total(), consistent)).append(" |\n");
        }
        if (consistent && data.total() != null) {
            int unclassified = data.total() - data.jobs().values().stream().mapToInt(Integer::intValue).sum();
            if (unclassified > 0) {
                answer.append("| 未分类 | ").append(unclassified).append(" | ")
                        .append(ratio(unclassified, data.total(), true)).append(" |\n");
            }
        }
    }

    private static void appendWarnings(StringBuilder answer, Data data, boolean consistent, int jobSum,
                                       Double highRiskRate, List<String> missing) {
        var warnings = new ArrayList<String>();
        if (!consistent) {
            warnings.add("数据一致性：岗位人数合计 " + jobSum + " 人超过总人数 " + data.total()
                    + " 人，岗位占比暂不计算，请核对数据后重新评估。");
        }
        if (data.maskRate() != null && data.maskRate() < MASK_REFERENCE_PERCENT) {
            warnings.add("防护依从性：防尘口罩佩戴率 " + percent(data.maskRate()) + "，低于 "
                    + MASK_REFERENCE_PERCENT + "% 的内部管理参考线，是当前已收集防护维度中最薄弱的环节。");
        }
        symptomWarnings(data).forEach(warnings::add);
        if (highRiskRate != null && highRiskRate >= HIGH_RISK_REFERENCE_RATE) {
            warnings.add("高危人群集中：高暴露岗位合计 " + highRiskCount(data.jobs()) + " 人，占 "
                    + percent(highRiskRate) + "，属于需要优先干预的高危人群。");
        }
        if ((data.exposureHours() != null && data.exposureHours() >= LONG_HOURS_REFERENCE)
                || (data.averageYears() != null && data.averageYears() >= LONG_YEARS_REFERENCE)) {
            warnings.add("暴露评估：" + exposureLine(data) + "，累计暴露负荷需要重点关注，"
                    + "建议结合现场粉尘浓度检测复核。");
        }
        if (!missing.isEmpty()) {
            warnings.add("数据完整性：缺少「" + String.join("、", missing) + "」，相应结论暂不下判断。");
        }
        if (warnings.isEmpty()) {
            warnings.add("现有数据未触发预警规则。样本量有限，仍需结合现场粉尘浓度检测与职业健康检查综合判断。");
        }
        for (int index = 0; index < warnings.size(); index++) {
            answer.append(index + 1).append(". ").append(warnings.get(index)).append('\n');
        }
    }

    private static List<String> symptomWarnings(Data data) {
        var warnings = new ArrayList<String>();
        data.symptoms().entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(entry -> {
                    int count = entry.getValue();
                    Double rate = data.total() == null ? null : count * 100.0 / data.total();
                    boolean flagged = data.total() == null
                            ? count >= SYMPTOM_REFERENCE_COUNT
                            : count >= SYMPTOM_REFERENCE_COUNT && rate >= SYMPTOM_REFERENCE_RATE;
                    if (data.total() != null && count > data.total()) {
                        warnings.add("数据一致性：症状「" + entry.getKey() + "」报告 " + count
                                + " 人超过总人数 " + data.total() + " 人，请核对数据。");
                    } else if (flagged) {
                        warnings.add("聚集性症状苗头：「" + entry.getKey() + "」报告 " + count + " 人"
                                + (rate == null ? "" : "（占 " + percent(rate) + "，按单一症状计）")
                                + "，达到聚集性症状关注条件（≥" + SYMPTOM_REFERENCE_COUNT + " 人且≥"
                                + decimal(SYMPTOM_REFERENCE_RATE) + "% 的内部参考线），"
                                + "建议核实作业环境与报告人员的就诊情况。");
                    }
                });
        return warnings;
    }

    private static String highRiskLine(Data data, Integer highRiskCount, Double highRiskRate) {
        if (data.jobs().isEmpty()) {
            return "待补充岗位分布";
        }
        String detail = data.jobs().entrySet().stream()
                .filter(entry -> HIGH_RISK_JOB.matcher(entry.getKey()).find())
                .map(entry -> entry.getKey() + " " + entry.getValue() + " 人")
                .reduce((left, right) -> left + "、" + right).orElse("未报告高暴露岗位");
        if (highRiskRate == null) {
            return detail + "（补充总人数后计算占比）";
        }
        return percent(highRiskRate) + "（" + detail + "）";
    }

    private static String exposureLine(Data data) {
        String hours = data.exposureHours() == null ? "每日暴露时长待补充"
                : "每日约 " + decimal(data.exposureHours()) + " 小时";
        String years = data.averageYears() == null ? "平均接尘工龄待补充"
                : "平均接尘工龄约 " + decimal(data.averageYears()) + " 年";
        return hours + "，" + years;
    }

    private static Integer highRiskCount(Map<String, Integer> jobs) {
        if (jobs.isEmpty()) {
            return null;
        }
        return jobs.entrySet().stream()
                .filter(entry -> HIGH_RISK_JOB.matcher(entry.getKey()).find())
                .mapToInt(Map.Entry::getValue).sum();
    }

    private static String ratio(int count, Integer total, boolean consistent) {
        if (total == null || total <= 0 || !consistent) {
            return "—";
        }
        return percent(count * 100.0 / total);
    }

    private static String percent(double value) {
        return decimal(value) + "%";
    }

    private static String decimal(double value) {
        return Math.abs(value - Math.rint(value)) < 1e-9
                ? Long.toString(Math.round(value))
                : String.format(Locale.ROOT, "%.1f", value);
    }

    private static Data merge(Data base, Data other) {
        return new Data(
                other.total() != null ? other.total() : base.total(),
                other.jobs().isEmpty() ? base.jobs() : other.jobs(),
                other.exposureHours() != null ? other.exposureHours() : base.exposureHours(),
                other.averageYears() != null ? other.averageYears() : base.averageYears(),
                other.maskRate() != null ? other.maskRate() : base.maskRate(),
                other.symptoms().isEmpty() ? base.symptoms() : other.symptoms(),
                other.dustType() != null ? other.dustType() : base.dustType());
    }

    private static Data fromText(String text) {
        Integer total = count(TOTAL, text);
        if (total == null) total = count(TOTAL_WITH_PLACE, text);
        if (total != null && total <= 0) total = null;

        var jobs = new LinkedHashMap<String, Integer>();
        collectJobs(JOB_A, text, jobs, 1, 2);
        collectJobs(JOB_B, text, jobs, 2, 1);

        var symptoms = new LinkedHashMap<String, Integer>();
        collectSymptoms(SYMPTOM_A, text, symptoms, 1, 2);
        collectSymptoms(SYMPTOM_B, text, symptoms, 2, 1);

        Double maskRate = rate(MASK_RATE, text);
        if (maskRate == null) maskRate = rate(MASK_PERCENT_IN_TEXT, text);
        if (maskRate == null) maskRate = maskRateFromCounts(text, total);

        Double hours = number(EXPOSURE_DAILY, text);
        if (hours == null) hours = number(EXPOSURE_TOTAL, text);
        if (hours != null && (hours < 0 || hours > 24)) hours = null;
        Double years = number(YEARS, text);
        if (years != null && (years < 0 || years > 60)) years = null;

        var dust = DUST_TYPE.matcher(text);
        return new Data(total, jobs, hours, years, maskRate, symptoms,
                dust.find() ? dust.group() : null);
    }

    private static void collectJobs(Pattern pattern, String text, Map<String, Integer> jobs,
                                    int nameGroup, int countGroup) {
        var matcher = pattern.matcher(text);
        while (matcher.find()) {
            Integer value = integer(matcher.group(countGroup));
            if (value != null && value >= 0) {
                jobs.putIfAbsent(matcher.group(nameGroup), value);
            }
        }
    }

    private static void collectSymptoms(Pattern pattern, String text, Map<String, Integer> symptoms,
                                        int nameGroup, int countGroup) {
        var matcher = pattern.matcher(text);
        while (matcher.find()) {
            Integer value = integer(matcher.group(countGroup));
            if (value != null && value >= 0) {
                symptoms.putIfAbsent(matcher.group(nameGroup), value);
            }
        }
    }

    private static Double maskRateFromCounts(String text, Integer total) {
        if (total == null) {
            return null;
        }
        Integer withMask = count(MASK_COUNT, text);
        if (withMask != null && withMask <= total) {
            return withMask * 100.0 / total;
        }
        Integer withoutMask = count(NO_MASK_COUNT, text);
        if (withoutMask != null && withoutMask <= total) {
            return (total - withoutMask) * 100.0 / total;
        }
        return null;
    }

    private static Double rate(Pattern pattern, String text) {
        Double value = number(pattern, text);
        return value != null && value >= 0 && value <= 100 ? value : null;
    }

    private static Integer count(Pattern pattern, String text) {
        var matcher = pattern.matcher(text);
        return matcher.find() ? integer(matcher.group(1)) : null;
    }

    private static Double number(Pattern pattern, String text) {
        var matcher = pattern.matcher(text);
        return matcher.find() ? number(matcher.group(1)) : null;
    }

    private static Integer integer(String text) {
        if (text == null || text.isBlank() || text.contains(".")) {
            return null;
        }
        if (text.matches("[0-9]+")) {
            try {
                long value = Long.parseLong(text);
                return value <= 1_000_000 ? (int) value : null;
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        return chinese(text);
    }

    private static Double number(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        if (text.matches("[0-9]+(?:\\.[0-9]{1,2})?")) {
            double value = Double.parseDouble(text);
            return Double.isFinite(value) ? value : null;
        }
        Integer value = chinese(text);
        return value == null ? null : value.doubleValue();
    }

    private static Integer chinese(String text) {
        int section = 0;
        int digit = 0;
        for (char character : text.toCharArray()) {
            int value = "零〇一二三四五六七八九".indexOf(character);
            if (character == '两') value = 2;
            if (value >= 0) {
                digit = value;
                continue;
            }
            int unit = switch (character) {
                case '十' -> 10;
                case '百' -> 100;
                case '千' -> 1000;
                default -> 0;
            };
            if (unit == 0) {
                return null;
            }
            section += (digit == 0 ? 1 : digit) * unit;
            digit = 0;
        }
        int total = section + digit;
        return total <= 1_000_000 ? total : null;
    }

    private static Data fromJson(String text, Data base) {
        try {
            JsonNode root = JSON.readTree(text);
            if (root == null || !root.isObject() || JSON_KEYS.stream().noneMatch(root::has)) {
                return null;
            }
            Integer total = value(root, "total", "总人数", "人数");
            if (total == null) total = base.total();
            var jobs = counts(root, base.jobs(), "jobs", "岗位", "岗位分布");
            Double hours = decimal(root, base.exposureHours(), "exposureHours", "每日暴露小时", "暴露时长");
            Double years = decimal(root, base.averageYears(), "averageYears", "平均工龄", "平均接尘工龄");
            Double mask = decimal(root, base.maskRate(), "maskRate", "口罩佩戴率");
            // JSON 中的口罩佩戴率既可以写 0.6，也可以写 60；小于等于 1 时按比例换算。
            if (mask != null && mask <= 1) {
                mask = Math.round(mask * 1000) / 10.0;
            }
            var symptoms = counts(root, base.symptoms(), "symptoms", "症状");
            String dust = textValue(root, base.dustType(), "dustType", "粉尘类型");
            if (total != null && total <= 0) total = null;
            if (hours != null && (hours < 0 || hours > 24)) hours = null;
            if (years != null && (years < 0 || years > 60)) years = null;
            if (mask != null && (mask < 0 || mask > 100)) mask = null;
            return new Data(total, jobs, hours, years, mask, symptoms, dust);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            return null;
        }
    }

    private static JsonNode node(JsonNode root, String... names) {
        for (String name : names) {
            if (root.has(name) && !root.get(name).isNull()) {
                return root.get(name);
            }
        }
        return null;
    }

    private static Integer value(JsonNode root, String... names) {
        JsonNode node = node(root, names);
        if (node == null || !node.isNumber() || !node.canConvertToInt()) {
            return null;
        }
        return node.asInt();
    }

    private static Double decimal(JsonNode root, Double fallback, String... names) {
        JsonNode node = node(root, names);
        if (node == null) {
            return fallback;
        }
        if (!node.isNumber() || !Double.isFinite(node.asDouble())) {
            return fallback;
        }
        return node.asDouble();
    }

    private static String textValue(JsonNode root, String fallback, String... names) {
        JsonNode node = node(root, names);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            return fallback;
        }
        return Normalizer.normalize(node.asText().strip(), Normalizer.Form.NFKC);
    }

    private static Map<String, Integer> counts(JsonNode root, Map<String, Integer> fallback, String... names) {
        JsonNode node = node(root, names);
        if (node == null) {
            return fallback;
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("岗位或症状分布必须是对象");
        }
        var values = new LinkedHashMap<String, Integer>();
        var fields = node.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (!entry.getValue().isIntegralNumber() || !entry.getValue().canConvertToInt()
                    || entry.getValue().asInt() < 0) {
                throw new IllegalArgumentException("人数必须是非负整数");
            }
            values.put(entry.getKey(), entry.getValue().asInt());
        }
        return values.isEmpty() ? fallback : values;
    }

    public record Data(Integer total, Map<String, Integer> jobs, Double exposureHours, Double averageYears,
                       Double maskRate, Map<String, Integer> symptoms, String dustType) {
        public Data {
            jobs = jobs == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(jobs));
            symptoms = symptoms == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(symptoms));
        }

        public static Data empty() {
            return new Data(null, Map.of(), null, null, null, Map.of(), null);
        }

        public List<String> missing() {
            var values = new ArrayList<String>();
            if (total == null) values.add("总人数");
            if (jobs.isEmpty()) values.add("岗位分布（各岗位人数）");
            if (exposureHours == null) values.add("每日粉尘暴露时长");
            if (averageYears == null) values.add("平均接尘工龄");
            if (maskRate == null) values.add("防尘口罩佩戴率");
            if (symptoms.isEmpty()) values.add("症状反馈人数（如干咳、胸闷）");
            return List.copyOf(values);
        }

        public boolean consistent() {
            return total == null || jobs.isEmpty()
                    || jobs.values().stream().mapToInt(Integer::intValue).sum() <= total;
        }
    }

    public record Result(AgentEnvelope envelope, Data data) {
    }
}
