package com.cp.agent.extract;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class RuleBasedExtractor implements SlotExtractor {
    private static final String NUMBER = "(?>\\d+(?:\\.\\d*\\d)?)";
    private static final String FOLLOWED_BY_ANOTHER_VALUE = "\\s*(?:[-~～至到]|\\.\\d|%|倍|及以上|及以下|以上|以下|左右)";
    private static final String SEPARATOR = "\\s*(?:为|是|等于|测得|测的是|测了|实测|约|[:=])?\\s*";
    private static final Pattern YEARS = Pattern.compile("(?<![0-9.])(" + NUMBER
            + "|[零〇一二两三四五六七八九十百]{1,6})\\s*年(半)?(?!\\s*(?:[-~～至到]|前|后|度))");
    private static final Pattern SILICA_PERCENT = Pattern.compile(
            "(?:游离\\s*(?:二氧化硅|sio2)|游离硅)(?:的)?(?:含量|占比)?"
                    + SEPARATOR + "(" + NUMBER + ")\\s*%(?!\\s*[-~～至到])", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONCENTRATION = Pattern.compile(
            "(?:实测(?:的)?(?:粉尘)?浓度|粉尘\\s*(?:实测浓度|浓度|测得|测的是)|(?:实测\\s*)?(?:c[\\s_-]*twa|8\\s*(?:小时|h)(?:\\s*时间加权平均)?\\s*浓度)"
                    + "|(?:实测|检测报告).{0,12}?(?:实测值|浓度))"
                    + SEPARATOR + "(" + NUMBER + ")(?!" + FOLLOWED_BY_ANOTHER_VALUE + "|\\s*(?:ppm|ppb|mg\\s*/\\s*l|µg|μg|ug|g\\s*/))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CONCENTRATION_EXCLUSION = Pattern.compile(
            "短时|瞬时|峰值|限值|标准值|未测|没测|假设|如果|不是|并非|比如|例如|预计|推测|估计|pc[\\s_-]*twa|stel|不超过|至少|最高|最低|大约|(?:估|猜|约).{0,4}\\d",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INTENSITY = Pattern.compile("劳动强度\\s*(?:为|是|:)?\\s*(IV|III|II|I)\\s*级?(?![a-zA-Z])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HEAVY_WORK = Pattern.compile("搬(?:石头|石块|重物)|扛");
    private static final Pattern SEATED_WORK = Pattern.compile("坐着.{0,6}(?:开|操作)(?:机器|设备)|(?:开|操作)(?:机器|设备).{0,6}坐着");

    private static final Pattern SILICA = Pattern.compile("矽尘|硅尘|掘进工|凿岩工|岩巷掘进");
    private static final Pattern COAL = Pattern.compile("煤尘|采煤工|采煤|挖煤|挖炭|炮采|综采");
    private static final Pattern OTHER = Pattern.compile("其他粉尘|其他无机粉尘");

    @Override
    public RiskSlots extract(String userInput) {
        String text = userInput == null ? "" : Normalizer.normalize(userInput, Normalizer.Form.NFKC);
        return new RiskSlots(dustType(text), percentage(text), concentration(text), laborIntensity(text), years(text));
    }

    private static String dustType(String text) {
        boolean silica = SILICA.matcher(text).find();
        boolean coal = COAL.matcher(text).find();
        boolean other = OTHER.matcher(text).find();
        if ((silica ? 1 : 0) + (coal ? 1 : 0) + (other ? 1 : 0) != 1) {
            return null;
        }
        return silica ? "SILICA" : coal ? "COAL" : "OTHER";
    }

    private static Double percentage(String text) {
        Double percent = uniqueNumber(SILICA_PERCENT, text);
        return percent != null && percent <= 100 ? percent : null;
    }

    private static Double concentration(String text) {
        Double result = null;
        for (String sentence : text.split("[,;。!?\\n]")) {
            if (CONCENTRATION_EXCLUSION.matcher(sentence).find()) {
                continue;
            }
            var match = CONCENTRATION.matcher(sentence);
            while (match.find()) {
                Double value = parseNumber(match.group(1));
                if (value == null || (result != null && !result.equals(value))) {
                    return null;
                }
                result = value;
            }
        }
        return result;
    }

    private static Double uniqueNumber(Pattern pattern, String text) {
        Double result = null;
        var match = pattern.matcher(text);
        while (match.find()) {
            Double value = parseNumber(match.group(1));
            if (value == null || (result != null && !result.equals(value))) {
                return null;
            }
            result = value;
        }
        return result;
    }

    private static String laborIntensity(String text) {
        var explicit = INTENSITY.matcher(text);
        if (explicit.find()) {
            String value = explicit.group(1).toUpperCase(Locale.ROOT);
            while (explicit.find()) {
                if (!value.equalsIgnoreCase(explicit.group(1))) {
                    return null;
                }
            }
            return value;
        }
        boolean heavy = HEAVY_WORK.matcher(text).find();
        boolean seated = SEATED_WORK.matcher(text).find();
        return heavy == seated ? null : heavy ? "III" : "I";
    }

    private static Double years(String text) {
        var match = YEARS.matcher(text);
        Double result = null;
        while (match.find()) {
            String number = match.group(1);
            Double value = Character.isDigit(number.charAt(0)) ? parseNumber(number) : (double) chineseInteger(number);
            if (value == null) {
                return null;
            }
            value += match.group(2) == null ? 0 : 0.5;
            if (result != null && !result.equals(value)) {
                return null;
            }
            result = value;
        }
        return result;
    }

    private static int chineseInteger(String text) {
        int total = 0;
        int digit = 0;
        for (char character : text.toCharArray()) {
            int unit = switch (character) {
                case '十' -> 10;
                case '百' -> 100;
                default -> 0;
            };
            if (unit == 0) {
                digit = switch (character) {
                    case '零', '〇' -> 0;
                    case '两' -> 2;
                    default -> "零一二三四五六七八九".indexOf(character);
                };
            } else {
                total += (digit == 0 ? 1 : digit) * unit;
                digit = 0;
            }
        }
        return total + digit;
    }

    private static Double parseNumber(String text) {
        double number = Double.parseDouble(text);
        return Double.isFinite(number) ? number : null;
    }

}
