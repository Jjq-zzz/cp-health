package com.cp.business.chat;

import com.cp.agent.extract.RiskSlots;
import com.cp.agent.extract.RuleBasedExtractor;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

enum FollowUpField {
    CONCENTRATION("measuredCtwa", "请看车间检测报告，实测粉尘浓度是多少？例如：6.2。"),
    SILICA("freeSilicaPercent", "体检报告或车间检测报告上有没有写“游离二氧化硅”百分比？例如：30%。"),
    LABOR("laborIntensity", "平时是坐着操作设备，还是做重体力活？例如：搬石头。"),
    DUST("dustType", "检测报告上写的是什么粉尘？例如：矽尘。");

    private static final String DIGITS = "零一二三四五六七八九";
    private static final Pattern UNKNOWN = Pattern.compile(
            "(?:我)?(?:不知道|不清楚|不晓得|没有(?:车间)?检测报告|没有数据|没测过|查不到)[。！!吧啊呀\\s]*");
    private static final Pattern NUMERIC = Pattern.compile(
            "(?:大概|大约|约)?\\s*(?:百分之\\s*)?([0-9]+(?:\\.[0-9]+)?|[零〇一二两三四五六七八九十百]+(?:点[零〇一二三四五六七八九]+)?)"
                    + "\\s*(%|mg(?:\\s*/\\s*m3)?|毫克(?:/立方米)?)?\\s*[吧啊呀。！!\\s]*");
    private static final RuleBasedExtractor RULES = new RuleBasedExtractor();
    final String key;
    final String prompt;

    FollowUpField(String key, String prompt) {
        this.key = key;
        this.prompt = prompt;
    }

    static boolean isUnknown(String input) {
        return UNKNOWN.matcher(input.strip()).matches();
    }

    RiskSlots fill(RiskSlots slots, String input) {
        String text = Normalizer.normalize(input.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return switch (this) {
            case CONCENTRATION -> {
                Double value = number(text);
                if (value == null) {
                    value = RULES.extract(text).measuredCtwa();
                }
                yield value == null ? null : new RiskSlots(slots.dustType(), slots.freeSilicaPercent(), value,
                        slots.laborIntensity(), slots.years());
            }
            case SILICA -> {
                Double value = number(text);
                if (value == null) {
                    value = RULES.extract(text).freeSilicaPercent();
                }
                yield value == null || value > 100 ? null : new RiskSlots(slots.dustType(), value,
                        slots.measuredCtwa(), slots.laborIntensity(), slots.years());
            }
            case LABOR -> {
                String labor = switch (text) {
                    case "i", "轻体力", "轻劳动" -> "I";
                    case "ii", "中等体力", "中等劳动" -> "II";
                    case "iii", "重体力", "重体力劳动" -> "III";
                    case "iv", "极重体力", "极重体力劳动" -> "IV";
                    default -> RULES.extract(text).laborIntensity();
                };
                yield labor == null ? null : new RiskSlots(slots.dustType(), slots.freeSilicaPercent(),
                        slots.measuredCtwa(), labor, slots.years());
            }
            case DUST -> {
                String dust = RULES.extract(text).dustType();
                yield dust == null ? null : new RiskSlots(dust, slots.freeSilicaPercent(),
                        slots.measuredCtwa(), slots.laborIntensity(), slots.years());
            }
        };
    }

    private Double number(String text) {
        var match = NUMERIC.matcher(text);
        if (!match.matches()) {
            return null;
        }
        String unit = match.group(2);
        boolean isPercent = text.contains("百分之") || "%".equals(unit);
        if ((this == CONCENTRATION && isPercent) || (this == SILICA && unit != null && !"%".equals(unit))) {
            return null;
        }
        String value = match.group(1);
        if (Character.isDigit(value.charAt(0))) {
            double number = Double.parseDouble(value);
            return Double.isFinite(number) ? number : null;
        }
        String[] parts = value.replace('〇', '零').split("点", 2);
        if (parts[0].length() > 6) {
            return null;
        }
        Double whole = RULES.extract(parts[0] + "年").years();
        if (whole == null || parts.length == 1) {
            return whole;
        }
        var digits = new StringBuilder("0.");
        for (char digit : parts[1].toCharArray()) {
            digits.append(DIGITS.indexOf(digit));
        }
        return whole + Double.parseDouble(digits.toString());
    }
}
