package com.cp.agent.edu;

import java.util.List;

public enum PreventionLevel {
    TERTIARY("三级预防（防恶化与康复）", "三", "康复、治疗、伤残、赔偿、随访、尘肺病人、已经确诊、生活指导"),
    SECONDARY("二级预防（早发现）", "二", "体检、胸片、筛查、早发现、健康监护、检查周期、多久查一次"),
    PRIMARY("一级预防（源头控制）", "一", "源头、工程、防护、口罩、通风、湿式作业、喷雾、替代、粉尘浓度"),
    UNKNOWN("", "", "");

    private final String label;
    private final List<String> keywords;

    PreventionLevel(String label, String number, String keywords) {
        this.label = label;
        this.keywords = number.isEmpty() ? List.of() : java.util.stream.Stream.concat(
                java.util.stream.Stream.of(number + "级预防"), java.util.Arrays.stream(keywords.split("、"))).toList();
    }

    public String label() {
        return label;
    }

    public static PreventionLevel classify(String query) {
        if (query != null) {
            for (var level : values()) {
                if (level.keywords.stream().anyMatch(query::contains)) {
                    return level;
                }
            }
        }
        return UNKNOWN;
    }
}
