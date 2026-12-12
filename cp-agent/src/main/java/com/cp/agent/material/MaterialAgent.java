package com.cp.agent.material;

import com.cp.agent.llm.LlmClient;
import com.cp.agent.llm.LlmException;
import com.cp.agent.llm.PromptResource;
import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.envelope.Citation;
import com.cp.common.enums.RiskLevel;
import com.cp.knowledge.SafeRetriever;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class MaterialAgent {
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern NUMBER = Pattern.compile("[\\p{N}零〇一二两三四五六七八九十百千万亿壹贰叁肆伍陆柒捌玖拾佰仟]");
    private static final Pattern ENGLISH_NUMBER = Pattern.compile(
            "\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|hundred|thousand|million|half|percent)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UNSAFE = Pattern.compile(
            "治好|根治|百分百|保证|确保治|包治|确诊|治愈率|包好|痊愈|诊断|分期|疑似尘肺|排除尘肺|处方|用药|服用|证书|证件|编号可查");
    private final Library library;
    private final SafeRetriever retrieval;
    private final LlmClient client;
    private final String prompt;
    private final boolean deferGeneration;

    public MaterialAgent(Path path, SafeRetriever retrieval, LlmClient client) throws IOException {
        this(path, retrieval, client, false);
    }

    public MaterialAgent(Path path, SafeRetriever retrieval, LlmClient client, boolean deferGeneration) throws IOException {
        this.deferGeneration = deferGeneration;
        try (var input = Files.newInputStream(path)) {
            library = JSON.readValue(input, Library.class);
        }
        this.retrieval = retrieval;
        this.client = client;
        this.prompt = client == null ? null : PromptResource.load("material.md");
        if (library.templates().isEmpty() || library.audiences().isEmpty() || library.tones().isEmpty()
                || !plain(library.callToAction()) || library.templates().stream().anyMatch(template ->
                !plain(template.name()) || template.sections().isEmpty()
                        || template.sections().size() != template.draft().size()
                        || template.sections().stream().anyMatch(section -> !plain(section))
                        || template.draft().stream().anyMatch(line -> !plain(line)))
                || library.audiences().keySet().stream().anyMatch(audience -> !plain(audience))
                || library.tones().stream().anyMatch(tone -> !plain(tone) || !plain(library.toneIntro().get(tone)))) {
            throw new IllegalArgumentException("物料模板或宣教文案未通过校验");
        }
    }

    public Result respond(String input, Request previous) {
        String text = input == null ? "" : input.strip();
        Template template = library.templates().stream().filter(item -> text.contains(item.id()) || text.contains(item.name()))
                .findFirst().orElse(null);
        String templateId = template == null ? previous.templateId() : template.id();
        String audience = library.audiences().entrySet().stream().filter(item -> text.contains(item.getKey())
                        || item.getValue().stream().anyMatch(text::contains))
                .max(Comparator.comparingInt(item -> item.getKey().length())).map(Map.Entry::getKey)
                .orElse(previous.audience());
        String tone = library.tones().stream().filter(text::contains).findFirst().orElse(previous.tone());
        var request = new Request(templateId, audience, tone);
        if (templateId.isEmpty()) {
            String options = String.join("、", library.templates().stream().map(Template::name).toList());
            return new Result(envelope("想生成哪类宣教物料？可选：" + options + "。", request, "materialTemplate", List.of()), request);
        }
        if (audience.isEmpty()) {
            return new Result(envelope("这份物料给谁看？例如：建筑工人、矿工或喷浆工。", request,
                    "materialAudience", List.of()), request);
        }
        var complete = new Request(templateId, audience, tone.isEmpty() ? "口语" : tone);
        if (deferGeneration) {
            return new Result(envelope("物料待生成。", complete, "materialGeneration", List.of()), complete);
        }
        return new Result(complete(complete), complete);
    }

    public AgentEnvelope complete(Request request) {
        var template = library.templates().stream().filter(item -> item.id().equals(request.templateId()))
                .findFirst().orElseThrow();
        if (!library.audiences().containsKey(request.audience()) || !library.tones().contains(request.tone())) {
            throw new IllegalArgumentException("物料受众或语气无效");
        }
        return generate(template, request);
    }

    private AgentEnvelope generate(Template template, Request request) {
        var verified = new LinkedHashMap<String, Citation>();
        for (var hit : retrieval.search(request.audience() + " 粉尘危害 防护用品 口罩 职业健康监护", 5)) {
            var chunk = hit.chunk();
            if (!"true".equalsIgnoreCase(chunk.meta().get("verified"))) continue;
            for (String line : chunk.text().split("(?<=[。！？\\n])")) {
                String sentence = line.strip();
                if (!sentence.isBlank() && !UNSAFE.matcher(normalize(sentence)).find()) {
                    verified.putIfAbsent(sentence, new Citation(chunk.std(), chunk.clause(), sentence));
                }
            }
        }

        Draft draft = modelDraft(template, request, verified);
        boolean offline = draft == null;
        if (offline) {
            draft = new Draft(template.draft().stream().map(part -> part.replace("{audience}", request.audience())).toList(),
                    List.of());
        }
        var content = new StringBuilder();
        if (offline) content.append("离线模板草稿\n").append(library.toneIntro().get(request.tone())).append('\n');
        content.append(template.name()).append(" · ").append(request.audience()).append('\n');
        for (int index = 0; index < template.sections().size(); index++) {
            String part = draft.parts().get(index);
            String section = template.sections().get(index);
            content.append('\n').append(section).append("：").append(part);
            if (index + 1 < template.sections().size()) content.append('\n');
        }
        if (!"行动号召".equals(template.sections().get(template.sections().size() - 1))) {
            content.append("\n\n行动号召：");
        }
        content.append(library.callToAction());
        return envelope(content.toString(), request, null, draft.citations());
    }

    private Draft modelDraft(Template template, Request request, Map<String, Citation> verified) {
        if (client == null) return null;
        try {
            String input = "模板：" + template.name() + "；受众：" + request.audience() + "；语气：" + request.tone()
                    + "；段落：" + String.join("、", template.sections()) + "\n已核验原文：\n" + String.join("\n", verified.keySet());
            String response = client.complete(prompt, input);
            if (response == null || response.isBlank()) return null;
            var root = JSON.readTree(response);
            var parts = root.path("parts");
            if (!root.isObject() || root.size() != 1 || !parts.isArray() || parts.size() != template.sections().size()) return null;

            var text = new ArrayList<String>();
            var citations = new ArrayList<Citation>();
            int size = 0;
            for (var part : parts) {
                if (!part.isTextual()) return null;
                String paragraph = part.asText().strip();
                String normalized = normalize(paragraph);
                if (paragraph.isBlank() || UNSAFE.matcher(normalized).find()) return null;
                size += paragraph.codePointCount(0, paragraph.length());
                if (containsNumber(paragraph)) {
                    Citation source = verified.get(paragraph);
                    if (source == null) return null;
                    if (!citations.contains(source)) citations.add(source);
                }
                text.add(paragraph);
            }
            int limit = template.maxSeconds() == null ? 1200 : template.maxSeconds() * 4;
            return size <= limit ? new Draft(text, citations) : null;
        } catch (LlmException | JsonProcessingException exception) {
            org.slf4j.LoggerFactory.getLogger(MaterialAgent.class).warn("模型物料未生成，使用离线模板");
            return null;
        }
    }

    private static boolean containsNumber(String text) {
        return NUMBER.matcher(text).find() || NUMBER.matcher(normalize(text)).find()
                || ENGLISH_NUMBER.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find();
    }

    private static boolean plain(String text) {
        return text != null && !text.isBlank() && !containsNumber(text)
                && !UNSAFE.matcher(normalize(text)).find();
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\s+", "");
    }

    private static AgentEnvelope envelope(String answer, Request request, String pending, List<Citation> citations) {
        var facts = new LinkedHashMap<>(Map.of("templateId", request.templateId(), "audience", request.audience(),
                "tone", request.tone(), "wordCount", Long.toString(answer.codePoints().filter(cp -> !Character.isWhitespace(cp)).count())));
        if (pending != null) facts.put("pendingField", pending);
        return new AgentEnvelope("material", answer, citations, List.of(), RiskLevel.UNKNOWN, Disclaimer.of(),
                List.of("no_diagnosis"), Map.copyOf(facts));
    }

    public record Request(String templateId, String audience, String tone) {
        public static Request empty() {
            return new Request("", "", "");
        }
    }

    public record Result(AgentEnvelope envelope, Request request) {
    }

    private record Draft(List<String> parts, List<Citation> citations) {
    }

    private record Template(String id, String name, Integer maxSeconds, List<String> sections, List<String> draft) {
    }

    private record Library(String _note, List<Template> templates, Map<String, List<String>> audiences,
                           List<String> tones, String callToAction, Map<String, String> toneIntro) {
    }
}
