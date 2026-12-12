package com.cp.business.archive;

import com.cp.agent.selfcheck.SelfCheckAgent;
import com.cp.business.material.MaterialJobs;
import com.cp.business.session.Session;
import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.Intent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class ArchiveService implements ArchiveSink {
    private static final Map<String, String> DUST = Map.of("SILICA", "矽尘", "COAL", "煤尘", "OTHER", "其他粉尘");
    private static final Map<String, String> TEMPLATES = Map.of(
            "short_video", "短视频脚本", "jingle", "顺口溜", "poster", "海报文案", "briefing", "班前会讲稿");
    private static final Set<String> AUDIENCES = Set.of("建筑工人", "矿工", "喷浆工", "粉尘作业人员", "职业卫生学生");
    private static final Set<String> TONES = Set.of("口语", "方言", "正式");
    private static final Set<String> GRADES = Set.of("0", "I", "II", "III", "IV", "UNDETERMINED");
    private static final Set<String> INTERVALS = Set.of("1年", "2年", "3年", "4年", "2～3年");
    private static final int CONTENT_LIMIT = 4000;

    private final ArchiveMapper mapper;
    private final SelfCheckAgent selfcheck;
    private final ObjectMapper json;
    private final ObjectProvider<MaterialJobs> materialJobs;

    public ArchiveService(ArchiveMapper mapper, SelfCheckAgent selfcheck, ObjectMapper json,
                          ObjectProvider<MaterialJobs> materialJobs) {
        this.mapper = mapper;
        this.selfcheck = selfcheck;
        this.json = json;
        this.materialJobs = materialJobs;
    }

    @Override
    @Transactional
    public void capture(Session previous, Session current, Intent intent, AgentEnvelope envelope, String input) {
        if (envelope.safetyFlags().stream().anyMatch(flag -> flag.equals("blocked_input") || flag.equals("blocked_output"))) {
            return;
        }
        var facts = envelope.facts();
        String session = current.sessionId();
        LocalDateTime time = LocalDateTime.now(ZoneOffset.UTC);
        switch (intent) {
            case RISK_ASSESS -> {
                String grade = facts.getOrDefault("grade", "");
                var slots = current.collectedSlots();
                if (!"risk".equals(envelope.agent()) || !GRADES.contains(grade) || slots == null) return;
                String dust = allowed(slots.dustType(), DUST.keySet());
                if (dust == null && slots.freeSilicaPercent() == null && slots.measuredCtwa() == null
                        && slots.laborIntensity() == null) return;
                mapper.insertRisk(new ArchiveMapper.Risk(event(session, "risk", time), session, dust,
                        decimal(slots.freeSilicaPercent(), 6, 2), decimal(slots.measuredCtwa(), 8, 3),
                        allowed(slots.laborIntensity(), Set.of("I", "II", "III", "IV")),
                        "UNDETERMINED".equals(grade) ? "UNKNOWN" : grade,
                        allowed(facts.get("examInterval"), INTERVALS), time));
            }
            case SELF_CHECK -> {
                String advice = allowed(facts.get("adviceLevel"), Set.of("INFO", "CONSULT", "URGENT"));
                if (!"selfcheck".equals(envelope.agent()) || advice == null) return;
                String answers;
                try {
                    answers = json.writeValueAsString(selfcheck.parse(input));
                } catch (JsonProcessingException exception) {
                    throw new IllegalStateException("无法序列化自查选项", exception);
                }
                mapper.insertSelfCheck(new ArchiveMapper.SelfCheck(event(session, "selfcheck", time), session,
                        answers, advice, Integer.parseInt(facts.get("positiveCount")), time));
            }
            case TRAINING -> {
                String mode = facts.getOrDefault("mode", "");
                if (!"training".equals(envelope.agent()) || !Set.of("grading", "record").contains(mode)
                        || current.trainingProgress() == null || current.trainingProgress().equals(previous.trainingProgress())) return;
                String wrong = facts.getOrDefault("wrongIds", "");
                if (!wrong.matches("(?:[a-zA-Z0-9_-]+(?:,[a-zA-Z0-9_-]+)*)?") || wrong.length() > 255) wrong = "";
                int score = Integer.parseInt(facts.get("score"));
                int total = Integer.parseInt(facts.get("total"));
                boolean passed = Boolean.parseBoolean(facts.get("passed"));
                var progress = previous.trainingProgress();
                Long attempt = progress != null && progress.completedAt() == null && !progress.answers().isEmpty()
                        ? mapper.latestExam(session) : null;
                if (attempt == null || mapper.updateExam(
                        new ArchiveMapper.Exam(attempt, session, score, total, passed, wrong, time)) == 0) {
                    mapper.insertExam(new ArchiveMapper.Exam(event(session, "exam", time), session,
                            score, total, passed, wrong, time));
                }
            }
            case MATERIAL -> {
                String template = allowed(facts.get("templateId"), TEMPLATES.keySet());
                if (!"material".equals(envelope.agent()) || template == null || facts.containsKey("pendingField")) return;
                String audience = allowed(facts.get("audience"), AUDIENCES);
                String tone = allowed(facts.get("tone"), TONES);
                // 只保留预设枚举和值，原稿可能包含可识别个人的内容。
                String summary = TEMPLATES.get(template) + " / " + (audience == null ? "其他受众" : audience)
                        + " / " + (tone == null ? "其他语气" : tone);
                String original = envelope.answer();
                boolean truncated = original != null && original.codePointCount(0, original.length()) > CONTENT_LIMIT;
                mapper.insertMaterial(new ArchiveMapper.Material(event(session, "material", time), session, template,
                        audience == null ? "其他受众" : audience, tone == null ? "其他语气" : tone, summary, truncated, time));
            }
            default -> { }
        }
    }

    private long event(String session, String kind, LocalDateTime time) {
        var entry = new ArchiveMapper.Event(session, kind, time);
        mapper.insertEvent(entry);
        return entry.id;
    }

    private static String allowed(String value, Set<String> choices) {
        return value != null && choices.contains(value) ? value : null;
    }

    private static BigDecimal decimal(Double value, int precision, int scale) {
        if (value == null || !Double.isFinite(value) || value < 0) return null;
        var rounded = BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP);
        return rounded.precision() <= precision ? rounded : null;
    }

    public Timeline timeline(String session) {
        Map<String, Integer> summary = new LinkedHashMap<>();
        List.of("risk", "selfcheck", "exam", "material").forEach(kind -> summary.put(kind, 0));
        var items = new ArrayList<>(mapper.timeline(session).stream().map(ArchiveService::item).toList());
        var jobs = materialJobs.getIfAvailable();
        if (jobs != null) {
            for (var material : jobs.completed(session)) {
                items.add(new Item("material", "宣教物料", TEMPLATES.getOrDefault(material.template(), "物料")
                        + " / " + material.audience(), material.createdAt(), null));
            }
            items.sort(Comparator.comparing(Item::createdAt).reversed());
        }
        items.forEach(entry -> summary.computeIfPresent(entry.type(), (kind, count) -> count + 1));
        return new Timeline(session, summary, List.copyOf(items));
    }

    private static Item item(ArchiveMapper.Row row) {
        String title;
        String detail;
        switch (row.kind()) {
            case "risk" -> {
                title = "岗位风险分级";
                detail = (row.dustType() == null ? "粉尘类型未确认" : DUST.get(row.dustType())) + " / "
                        + ("UNKNOWN".equals(row.grade()) ? "未判定" : row.grade() + "级")
                        + (row.examInterval() == null ? "" : " / 在岗检查参考周期 " + row.examInterval());
            }
            case "selfcheck" -> {
                title = "症状自查";
                detail = switch (row.adviceLevel() == null ? "" : row.adviceLevel()) {
                    case "URGENT" -> "请尽快就医";
                    case "CONSULT" -> "建议咨询专业机构";
                    case "INFO" -> "查看职业健康防护指引";
                    default -> "查看自查建议";
                };
            }
            case "exam" -> {
                title = "培训考核";
                detail = "得分 " + row.score() + (Boolean.TRUE.equals(row.passed()) ? " / 已通过" : "");
            }
            case "material" -> { title = "宣教物料"; detail = TEMPLATES.get(row.templateId()) + " / " + row.audience(); }
            default -> throw new IllegalStateException("档案类型无效");
        }
        Instant nextExamAt = "risk".equals(row.kind()) ? nextExamAt(row.createdAt(), row.examInterval()) : null;
        return new Item(row.kind(), title, detail, row.createdAt().toInstant(ZoneOffset.UTC), nextExamAt);
    }

    /**
     * 按在岗检查参考周期推算下次检查日期。周期可能是区间（如「2～3年」），取较早的一年。
     */
    private static Instant nextExamAt(LocalDateTime createdAt, String interval) {
        if (createdAt == null || interval == null) return null;
        var matcher = Pattern.compile("\\d").matcher(interval);
        if (!matcher.find()) return null;
        int years = Integer.parseInt(matcher.group());
        if (years < 1 || years > 10) return null;
        return createdAt.plusYears(years).toInstant(ZoneOffset.UTC);
    }

    public String export(String session) {
        var text = new StringBuilder("# 职业健康档案\n\n生成时间：" + Instant.now()
                + "\n\n本档案由系统生成，不是官方职业健康监护档案。\n\n" + Disclaimer.of() + "\n\n## 时间线\n\n");
        var items = timeline(session).items();
        if (items.isEmpty()) text.append("暂无记录。\n");
        Instant nearestExam = null;
        for (var item : items) {
            text.append("- ").append(item.createdAt()).append("　")
                    .append(item.title()).append("　").append(item.detail());
            if (item.nextExamAt() != null) {
                text.append("　下次检查 ").append(item.nextExamAt().atZone(ZoneOffset.UTC).toLocalDate());
                if (nearestExam == null || item.nextExamAt().isBefore(nearestExam)) nearestExam = item.nextExamAt();
            }
            text.append('\n');
        }
        if (nearestExam != null) {
            text.append("\n下次在岗职业健康检查：").append(nearestExam.atZone(ZoneOffset.UTC).toLocalDate()).append('\n');
        }
        return text.append("\n## 标准依据\n\n- GBZ/T 229.1-2025《职业病危害作业分级标准 第1部分：生产性粉尘》\n")
                .append("- GBZ 188-2025《职业健康监护技术规范》\n- 《中华人民共和国职业病防治法》\n").toString();
    }

    @Transactional
    public int delete(String session) {
        var jobs = materialJobs.getIfAvailable();
        int removed = jobs == null ? 0 : jobs.delete(session);
        return mapper.deleteSession(session) + removed;
    }

    public record Timeline(String sessionId, Map<String, Integer> summary, List<Item> items) {}
    public record Item(String type, String title, String detail, Instant createdAt, Instant nextExamAt) {}
}
