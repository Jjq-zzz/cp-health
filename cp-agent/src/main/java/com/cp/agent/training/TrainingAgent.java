package com.cp.agent.training;

import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.Action;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.envelope.Citation;
import com.cp.common.enums.RiskLevel;
import com.cp.knowledge.CitationService;
import com.cp.knowledge.ClauseChunk;
import com.cp.knowledge.Hit;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

public final class TrainingAgent {
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Progress EMPTY = new Progress(Map.of(), null);
    private final List<Question> questions;
    private final Map<String, ClauseChunk> clauses;
    private final Clock clock;
    private final int passScore;
    private final String publicQuestions;
    private final CitationService citations = new CitationService();

    public TrainingAgent(Path file, List<ClauseChunk> corpus, Clock clock) throws IOException {
        Bank bank;
        try (var input = Files.newInputStream(file)) {
            bank = JSON.readValue(input, Bank.class);
        }
        this.clock = clock;
        passScore = bank.passScore();
        questions = List.copyOf(bank.questions());
        clauses = corpus.stream().collect(Collectors.toUnmodifiableMap(
                chunk -> chunk.std() + " " + chunk.clause(), Function.identity(), (first, second) -> first));
        var ids = new HashSet<String>();
        if (questions.isEmpty() || passScore < 1 || passScore > 100 || questions.stream().anyMatch(question ->
                question.id() == null || !question.id().matches("[a-zA-Z0-9_-]+") || !ids.add(question.id())
                        || question.stem() == null || question.stem().isBlank()
                        || question.options() == null || question.options().size() < 2
                        || question.options().stream().anyMatch(option -> option == null || option.isBlank())
                        || question.answerIndex() < 0 || question.answerIndex() >= question.options().size()
                        || question.explanation() == null || question.explanation().isBlank()
                        || question.sourceClause() == null || !clauses.containsKey(question.sourceClause()))) {
            throw new IllegalArgumentException("题库无效，须检查题目、正确选项和引用条款");
        }
        publicQuestions = JSON.writeValueAsString(questions.stream()
                .map(question -> new PublicQuestion(question.id(), question.stem(), question.options())).toList());
    }

    public static boolean looksLikeAnswer(String message) {
        return message != null && message.stripLeading().startsWith("{")
                && (message.contains("\"questionId\"") || message.contains("\"choice\""));
    }

    public Result respond(String message, Progress progress) {
        String input = message == null ? "" : message.strip();
        if ("重新答题".equals(input)) progress = EMPTY;
        if (looksLikeAnswer(input)) {
            if (progress == null) {
                return new Result(quiz("请先开始本次培训考核。", EMPTY), EMPTY);
            }
            return answer(input, progress);
        }
        var current = progress == null ? EMPTY : progress;
        if (current.completedAt() != null) {
            return record(current, "", List.of());
        }
        String intro = current.answers().isEmpty() ? "岗前培训考核。请按题号提交选项，choice 从零开始。"
                : "继续培训考核，之前的作答已保留。";
        return new Result(quiz(intro, current), current);
    }

    private Result answer(String input, Progress progress) {
        try {
            var json = JSON.readTree(input);
            var id = json.path("questionId");
            var choice = json.path("choice");
            if (!json.isObject() || json.size() != 2 || !id.isTextual()
                    || !choice.isIntegralNumber() || !choice.canConvertToInt()) {
                return invalid(progress);
            }
            var question = questions.stream().filter(item -> item.id().equals(id.asText())).findFirst().orElse(null);
            if (question == null || choice.asInt() < 0 || choice.asInt() >= question.options().size()) {
                return invalid(progress);
            }
            if (progress.answers().containsKey(question.id())) {
                String tip = "这道题已作答。";
                return progress.completedAt() == null ? new Result(grading(tip, progress, List.of()), progress)
                        : record(progress, tip, List.of());
            }
            boolean correct = choice.asInt() == question.answerIndex();
            var answers = new LinkedHashMap<>(progress.answers());
            answers.put(question.id(), correct);
            boolean complete = answers.size() == questions.size();
            var next = new Progress(answers, complete ? clock.instant() : null);
            String feedback = correct ? "回答正确。" : "再接再厉。正确选项是「"
                    + question.options().get(question.answerIndex()) + "」。";
            feedback += question.explanation();
            var sources = correct ? List.<Citation>of()
                    : List.of(citations.toCitation(new Hit(clauses.get(question.sourceClause()), 0)));
            return complete ? record(next, feedback, sources) : new Result(grading(feedback, next, sources), next);
        } catch (JsonProcessingException exception) {
            return invalid(progress);
        }
    }

    private Result invalid(Progress progress) {
        String tip = "题号或选项无效，请提交 questionId 和从零开始的整数 choice。";
        return progress.completedAt() == null ? new Result(grading(tip, progress, List.of()), progress)
                : record(progress, tip, List.of());
    }

    private AgentEnvelope quiz(String intro, Progress progress) {
        String text = questions.stream().filter(q -> !progress.answers().containsKey(q.id()))
                .map(q -> q.id() + "　" + q.stem() + "\n" + IntStream.range(0, q.options().size())
                        .mapToObj(i -> i + "　" + q.options().get(i)).collect(Collectors.joining("\n")))
                .collect(Collectors.joining("\n\n"));
        var facts = new LinkedHashMap<>(facts("quiz", progress));
        facts.put("questions", publicQuestions);
        facts.put("answeredIds", String.join(",", progress.answers().keySet()));
        return envelope(intro + "\n\n" + text, List.of(), List.of(new Action("start_quiz", "开始答题")), facts);
    }

    private AgentEnvelope grading(String feedback, Progress progress, List<Citation> sources) {
        var facts = new LinkedHashMap<>(facts("grading", progress));
        facts.put("answeredIds", String.join(",", progress.answers().keySet()));
        return envelope(feedback + "\n已答 " + progress.answers().size() + " / " + questions.size() + " 题。",
                sources, List.of(), facts);
    }

    private Result record(Progress progress, String feedback, List<Citation> sources) {
        int score = score(progress);
        boolean passed = score >= passScore;
        var facts = new LinkedHashMap<>(facts("record", progress));
        facts.put("completedAt", progress.completedAt().toString());
        facts.put("passed", Boolean.toString(passed));
        String answer = passed ? "培训记录已生成。" : "本次未达到及格分，建议复习错题后重新答题。";
        answer += "\n得分：" + score + "，及格分：" + passScore + "。错题：" + wrongItems(progress)
                + "。完成时间：" + progress.completedAt() + "。";
        if (passed) answer += "\n本记录为系统学习凭证，不是官方资格证书。";
        if (!feedback.isBlank()) answer = feedback + "\n" + answer;
        return new Result(envelope(answer, sources, List.of(new Action("restart_quiz", "重新答题")), facts), progress);
    }

    private Map<String, String> facts(String mode, Progress progress) {
        var wrong = questions.stream().filter(question -> Boolean.FALSE.equals(progress.answers().get(question.id())))
                .map(Question::id).collect(Collectors.joining(","));
        return Map.of("mode", mode, "score", Integer.toString(score(progress)), "total", Integer.toString(questions.size()),
                "wrongIds", wrong, "answered", Integer.toString(progress.answers().size()));
    }

    private String wrongItems(Progress progress) {
        String wrong = questions.stream().filter(q -> Boolean.FALSE.equals(progress.answers().get(q.id())))
                .map(q -> q.id() + " " + q.stem()).collect(Collectors.joining("；"));
        return wrong.isEmpty() ? "无" : wrong;
    }

    private int score(Progress progress) {
        return (int) Math.round(100.0 * progress.answers().values().stream().filter(Boolean.TRUE::equals).count()
                / questions.size());
    }

    private static AgentEnvelope envelope(String answer, List<Citation> citations, List<Action> actions,
                                          Map<String, String> facts) {
        return new AgentEnvelope("training", answer, citations, actions, RiskLevel.UNKNOWN, Disclaimer.of(),
                List.of("no_diagnosis"), Map.copyOf(facts));
    }

    public record Progress(Map<String, Boolean> answers, Instant completedAt) {
        public Progress {
            answers = Map.copyOf(answers);
        }
    }

    public record Result(AgentEnvelope envelope, Progress progress) {
    }

    private record Question(String id, String stem, List<String> options, int answerIndex,
                            String explanation, String sourceClause) {
    }

    private record PublicQuestion(String id, String stem, List<String> options) {
    }

    private record Bank(String _note, int passScore, List<Question> questions) {
    }
}
