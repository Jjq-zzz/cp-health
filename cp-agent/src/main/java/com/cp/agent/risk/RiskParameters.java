package com.cp.agent.risk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public record RiskParameters(SilicaWeights freeSilicaWeight, GradeThresholds gradeThresholds,
                             Map<String, BigDecimal> laborIntensityWeight,
                             Map<String, List<String>> managementByGrade, DustLimits dustLimits) {
    public static RiskParameters load(Path path) throws IOException {
        var mapper = new ObjectMapper();
        try (InputStream input = Files.newInputStream(path)) {
            JsonNode root = mapper.readTree(input);
            stripNotes(root);
            if (root instanceof ObjectNode object) {
                object.remove(List.of("deprecated", "exposureRatioWeight", "gradeIndex"));
            }
            return mapper.treeToValue(root, RiskParameters.class);
        }
    }

    private static void stripNotes(JsonNode node) {
        if (node instanceof ObjectNode object) {
            var fields = object.fieldNames();
            while (fields.hasNext()) {
                if (fields.next().startsWith("_")) {
                    fields.remove();
                }
            }
        }
        node.forEach(RiskParameters::stripNotes);
    }

    public record SilicaWeights(List<SilicaBand> rules) {
    }

    public record SilicaBand(BigDecimal minInclusive, BigDecimal minExclusive, BigDecimal maxInclusive,
                            BigDecimal maxExclusive, BigDecimal wm) {
        boolean contains(BigDecimal percent) {
            return (minInclusive == null || percent.compareTo(minInclusive) >= 0)
                    && (minExclusive == null || percent.compareTo(minExclusive) > 0)
                    && (maxInclusive == null || percent.compareTo(maxInclusive) <= 0)
                    && (maxExclusive == null || percent.compareTo(maxExclusive) < 0);
        }

        boolean belowSilicaThreshold() {
            return minInclusive == null && minExclusive == null;
        }

        String silicaLimitKey() {
            if (maxInclusive == null) {
                return "over" + minExclusive.stripTrailingZeros().toPlainString();
            }
            BigDecimal lower = minInclusive == null ? minExclusive : minInclusive;
            return lower.stripTrailingZeros().toPlainString() + "to" + maxInclusive.stripTrailingZeros().toPlainString();
        }
    }

    public record GradeThresholds(List<GradeRule> rules) {
    }

    public record GradeRule(String grade, String label, String condition) {
    }

    public record DustLimits(SilicaLimits silicaDust, DustLimit coalDust, DustLimit otherDust) {
    }

    public record SilicaLimits(Map<String, BigDecimal> totalDustPcTwaMgPerM3,
                               Map<String, BigDecimal> respirableDustPcTwaMgPerM3,
                               String sourceClause, String standardVersion,
                               boolean verified, boolean amendmentChecked) {
        DustLimit inBand(SilicaBand band) {
            String key = band.silicaLimitKey();
            return new DustLimit(totalDustPcTwaMgPerM3.get(key), respirableDustPcTwaMgPerM3.get(key),
                    sourceClause, standardVersion, verified, amendmentChecked, null, null);
        }
    }

    public record DustLimit(BigDecimal totalDustPcTwaMgPerM3, BigDecimal respirableDustPcTwaMgPerM3,
                            String sourceClause, String standardVersion, boolean verified, boolean amendmentChecked,
                            String freeSilicaCondition, String note) {
        BigDecimal limit() {
            return respirableDustPcTwaMgPerM3 != null ? respirableDustPcTwaMgPerM3 : totalDustPcTwaMgPerM3;
        }
    }
}
