package com.cp.agent.risk;

import com.cp.common.enums.RiskLevel;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

public final class RiskGradingService {
    static final String UNDETERMINED = "UNDETERMINED";
    static final String CHECK_REPORT = "请查阅用人单位工作场所职业病危害检测报告，或委托有资质的机构实测";
    static final String CHECK_LIMIT = "请由职业卫生专业人员核对适用限值及修改单";
    private static final String GRADING_STANDARD = "GBZ/T 229.1-2025";
    private static final String LIMIT_STANDARD = "GBZ 2.1-2019";
    private static final BigDecimal MAX_PERCENT = BigDecimal.valueOf(100);
    private static final Pattern CONDITION = Pattern.compile("([BG])\\s*(==|<=|>=|<|>)\\s*(\\d+(?:\\.\\d+)?)");

    private final RiskParameters parameters;
    private final List<GradeCondition> grades;

    public RiskGradingService(RiskParameters parameters) {
        this.parameters = parameters;
        grades = parameters.gradeThresholds().rules().stream().map(rule -> new GradeCondition(rule,
                Arrays.stream(rule.condition().split("&&", -1)).map(RiskGradingService::parseComparison).toList()))
                .toList();
    }

    public RiskGrade grade(RiskInput input) {
        List<String> missing = new ArrayList<>();
        BigDecimal silica = decimal(input.freeSilicaPercent());
        BigDecimal concentration = decimal(input.measuredCtwa());
        BigDecimal wl = input.laborIntensity() == null ? null
                : parameters.laborIntensityWeight().get(input.laborIntensity());
        if (silica == null || silica.signum() < 0 || silica.compareTo(MAX_PERCENT) > 0) {
            missing.add("freeSilicaPercent");
        }
        if (concentration == null || concentration.signum() < 0) {
            missing.add("measuredCtwa");
        }
        if (wl == null || wl.signum() <= 0) {
            missing.add("laborIntensity");
        }
        if (dustType(input.dustType()) == null) {
            missing.add("dustType");
        }
        if (!missing.isEmpty()) {
            return undetermined(missing, List.of(GRADING_STANDARD + " 4.2.1", GRADING_STANDARD + " 4.2.3"),
                    missing.contains("measuredCtwa") ? CHECK_REPORT : "请补充或核对检测报告中的作业资料");
        }

        var band = parameters.freeSilicaWeight().rules().stream().filter(rule -> rule.contains(silica))
                .findFirst().orElse(null);
        String effective = effectiveDust(input.dustType(), band);
        if (effective == null) {
            return undetermined(List.of("dustType", "freeSilicaPercent"),
                    List.of(LIMIT_STANDARD + " 4.2-注", GRADING_STANDARD + " 4.2.2"),
                    "请核对粉尘种类和游离二氧化硅含量");
        }
        var limits = parameters.dustLimits();
        var selected = switch (effective) {
            case "SILICA" -> limits.silicaDust().inBand(band);
            case "COAL" -> limits.coalDust();
            default -> limits.otherDust();
        };
        BigDecimal limit = selected.limit();
        String limitBasis = (selected.standardVersion() == null ? LIMIT_STANDARD : selected.standardVersion())
                + " " + selected.sourceClause().split("\\s+", 2)[0];
        if (!selected.verified() || !selected.amendmentChecked() || limit == null || limit.signum() <= 0) {
            return undetermined(List.of(), List.of(limitBasis, GRADING_STANDARD + " 4.4.2"), CHECK_LIMIT);
        }

        // 同分母比较 B 和 G，显示时才做除法，避免临界值的舍入误差。
        BigDecimal wbNumerator = concentration.compareTo(limit) > 0 ? concentration : BigDecimal.ZERO;
        BigDecimal gNumerator = band.wm().multiply(wbNumerator).multiply(wl);
        var rule = grades.stream()
                .filter(candidate -> candidate.comparisons().stream()
                        .allMatch(comparison -> comparison.matches(concentration, gNumerator, limit)))
                .findFirst().orElseThrow(() -> new IllegalStateException("分级规则缺少适用条件")).rule();
        List<String> basis = new ArrayList<>(List.of(limitBasis, GRADING_STANDARD + " 4.4.2"));
        if ("COAL".equals(input.dustType()) && "SILICA".equals(effective)) {
            basis.add(LIMIT_STANDARD + " 4.2-注");
        }
        basis.add(GRADING_STANDARD + " " + managementClause(rule.grade()));
        basis.addAll(List.of(GRADING_STANDARD + " 4.2.2", GRADING_STANDARD + " 4.2.3",
                GRADING_STANDARD + " 4.2.4", GRADING_STANDARD + " 4.4.1"));
        return new RiskGrade(rule.grade(), rule.label(), riskLevel(rule.grade()), band.wm().doubleValue(),
                divide(wbNumerator, limit), wl.doubleValue(), divide(gNumerator, limit),
                limit.stripTrailingZeros().toPlainString() + " mg/m³", List.of(), basis,
                parameters.managementByGrade().getOrDefault(rule.grade(), List.of()));
    }

    String effectiveDust(RiskInput input) {
        BigDecimal silica = decimal(input.freeSilicaPercent());
        if (silica == null || silica.signum() < 0 || silica.compareTo(MAX_PERCENT) > 0) {
            return null;
        }
        return effectiveDust(input.dustType(), parameters.freeSilicaWeight().rules().stream()
                .filter(rule -> rule.contains(silica)).findFirst().orElse(null));
    }

    private static String effectiveDust(String dust, RiskParameters.SilicaBand band) {
        if (dustType(dust) == null || band == null) {
            return null;
        }
        if (band.belowSilicaThreshold()) {
            return "SILICA".equals(dust) ? null : dust;
        }
        return "OTHER".equals(dust) ? null : "SILICA";
    }

    private static String dustType(String dust) {
        return "SILICA".equals(dust) || "COAL".equals(dust) || "OTHER".equals(dust) ? dust : null;
    }

    private static double divide(BigDecimal value, BigDecimal limit) {
        return value.divide(limit, MathContext.DECIMAL128).doubleValue();
    }

    private static BigDecimal decimal(Double value) {
        return value != null && Double.isFinite(value) ? BigDecimal.valueOf(value) : null;
    }

    private static RiskGrade undetermined(List<String> missing, List<String> basis, String measure) {
        return new RiskGrade(UNDETERMINED, "", RiskLevel.UNKNOWN, -1, -1, -1, -1, "",
                missing, basis, List.of(measure));
    }

    private static String managementClause(String grade) {
        return switch (grade) {
            case "0" -> "5.1";
            case "I" -> "5.2";
            case "II" -> "5.3";
            case "III" -> "5.4";
            case "IV" -> "5.5";
            default -> throw new IllegalStateException("未知作业等级 " + grade);
        };
    }

    private static RiskLevel riskLevel(String grade) {
        return switch (grade) {
            case "0", "I" -> RiskLevel.LOW;
            case "II" -> RiskLevel.MEDIUM;
            case "III", "IV" -> RiskLevel.HIGH;
            default -> RiskLevel.UNKNOWN;
        };
    }

    private static Comparison parseComparison(String condition) {
        var match = CONDITION.matcher(condition.strip());
        if (!match.matches()) {
            throw new IllegalArgumentException("不支持的分级条件 " + condition);
        }
        return new Comparison("B".equals(match.group(1)), match.group(2), new BigDecimal(match.group(3)));
    }

    private record GradeCondition(RiskParameters.GradeRule rule, List<Comparison> comparisons) {
    }

    private record Comparison(boolean ratio, String operator, BigDecimal threshold) {
        boolean matches(BigDecimal concentration, BigDecimal index, BigDecimal denominator) {
            int order = (ratio ? concentration : index).compareTo(threshold.multiply(denominator));
            return switch (operator) {
                case "==" -> order == 0;
                case "<=" -> order <= 0;
                case ">=" -> order >= 0;
                case "<" -> order < 0;
                case ">" -> order > 0;
                default -> throw new IllegalStateException("不支持的比较符");
            };
        }
    }
}
