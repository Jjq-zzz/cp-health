package com.cp.agent.selfcheck;

import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.Action;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.RiskLevel;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class SelfCheckAgent {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern UNSAFE = Pattern.compile(
            "概率|可能性为|患病的风险|\\d+(?:\\.\\d+)?\\s*%|可疑尘肺|疑似尘肺|建议按尘肺处理|确诊|排除|筛查结论|初筛结果");
    private static final Pattern REPLY = Pattern.compile("第\\s*([1-9][0-9]{0,2})\\s*题\\s*[:：]?\\s*(是|否)");
    private static final Pattern START = Pattern.compile("^\\s*(?:[（(]?第\\s*[1-9][0-9]*\\s*题|\\{)");
    private static final String FORMAT = "请逐题回答“是”或“否”，例如：第1题否，第2题是。也可以提交以题目编号或题目 ID 为键的 JSON。";

    private final List<Question> questions;
    private final Map<String, String> advice;
    private final String serializedQuestions;

    public SelfCheckAgent(Path path) throws IOException {
        try (var stream = Files.newInputStream(path)) {
            var data = JSON.readValue(stream, Questionnaire.class);
            questions = List.copyOf(data.questions());
            advice = Map.copyOf(data.advice());
        }
        validate();
        serializedQuestions = JSON.writeValueAsString(questions);
    }

    public static boolean looksLikeAnswers(String text) {
        return text != null && START.matcher(text).find();
    }

    public AgentEnvelope questionnaire() {
        return questionnaire("下面是症状自查问卷，仅用于症状提示，不能代替医生。");
    }

    public AgentEnvelope submit(String text) {
        var answers = parse(text);
        boolean urgent = questions.stream().anyMatch(question -> question.redFlag()
                && Boolean.TRUE.equals(answers.get(question.id())));
        if (!urgent && answers.size() < questions.size()) {
            return questionnaire("答案不完整或格式无法识别，请按问卷重新填写。");
        }

        boolean symptomatic = questions.stream().anyMatch(question -> "symptom".equals(question.kind())
                && Boolean.TRUE.equals(answers.get(question.id())));
        String level = urgent ? "URGENT" : symptomatic ? "CONSULT" : "INFO";
        long count = answers.values().stream().filter(Boolean.TRUE::equals).count();
        return envelope(advice.get(level), List.of(),
                urgent ? List.of("no_diagnosis", "urgent_referral") : List.of("no_diagnosis"),
                Map.of("stage", "result", "adviceLevel", level, "positiveCount", Long.toString(count)));
    }

    private AgentEnvelope questionnaire(String intro) {
        return envelope(intro + FORMAT, questions.stream().map(question -> new Action("answer", question.text())).toList(),
                List.of("no_diagnosis"), Map.of("stage", "questions", "questions", serializedQuestions));
    }

    private Map<String, Boolean> parse(String input) {
        if (input == null || input.isBlank()) {
            return Map.of();
        }
        var answers = new HashMap<String, Boolean>();
        String text = input.strip();
        if (text.startsWith("{")) {
            try {
                JsonNode object = JSON.readTree(text);
                if (object.isObject() && object.size() == 1 && object.has("answers")) {
                    object = object.path("answers");
                }
                if (!object.isObject()) {
                    return Map.of();
                }
                var fields = object.fields();
                while (fields.hasNext()) {
                    var pair = fields.next();
                    JsonNode value = pair.getValue();
                    String word = value.asText();
                    if ((!value.isBoolean() && !(value.isTextual() && ("是".equals(word) || "否".equals(word))))
                            || !put(answers, pair.getKey(), value.isBoolean() ? value.asBoolean() : "是".equals(word))) {
                        return Map.of();
                    }
                }
            } catch (JsonProcessingException exception) {
                return Map.of();
            }
            return answers;
        }
        for (String part : Normalizer.normalize(text, Normalizer.Form.NFKC).split("[,、;。\\s]+(?=\\s*第)|[,、;。]+")) {
            var match = REPLY.matcher(part.strip());
            if (!match.matches() || !put(answers, match.group(1), "是".equals(match.group(2)))) {
                return Map.of();
            }
        }
        return answers;
    }

    private boolean put(Map<String, Boolean> answers, String key, boolean value) {
        String id = key;
        if (key.matches("[1-9][0-9]{0,2}")) {
            int index = Integer.parseInt(key) - 1;
            if (index >= questions.size()) {
                return false;
            }
            id = questions.get(index).id();
        }
        String resolved = id;
        return questions.stream().anyMatch(question -> question.id().equals(resolved))
                && answers.putIfAbsent(resolved, value) == null;
    }

    private void validate() {
        Set<String> ids = new HashSet<>();
        if (questions.isEmpty() || questions.stream().anyMatch(question -> question.id() == null
                || !question.id().matches("[a-zA-Z][a-zA-Z0-9_-]*") || !ids.add(question.id())
                || question.text() == null || question.text().isBlank()
                || !List.of("symptom", "exposure").contains(question.kind())
                || (question.redFlag() && !"symptom".equals(question.kind())))) {
            throw new IllegalArgumentException("自查问卷题目配置无效");
        }
        for (String level : List.of("INFO", "CONSULT", "URGENT")) {
            String text = advice.getOrDefault(level, "");
            if (text.isBlank() || UNSAFE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find()
                    || !text.contains("不等于") || !text.contains("不能代替医生") || !text.contains("职业病防治院")) {
                throw new IllegalArgumentException("自查建议配置未通过安全校验：" + level);
            }
        }
    }

    private static AgentEnvelope envelope(String answer, List<Action> actions, List<String> flags,
                                          Map<String, String> facts) {
        return new AgentEnvelope("selfcheck", answer, List.of(), actions, RiskLevel.UNKNOWN, Disclaimer.of(), flags, facts);
    }

    private record Questionnaire(String _note, List<Question> questions, Map<String, String> advice) {
    }

    private record Question(String id, String text, String kind, boolean redFlag) {
    }
}
