package com.cp.business.chat;

import com.cp.agent.AgentOperations;
import com.cp.agent.ChatOrchestrator;
import com.cp.agent.extract.RiskSlots;
import com.cp.agent.risk.RiskGradingService;
import com.cp.agent.safety.SafetyGuard;
import com.cp.business.archive.ArchiveSink;
import com.cp.business.material.MaterialJobs;
import org.springframework.beans.factory.ObjectProvider;
import com.cp.business.session.Session;
import com.cp.business.session.SessionStore;
import com.cp.business.web.ApiException;
import com.cp.business.web.RequestMetrics;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.Intent;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.Set;

@Service
public final class ChatService {
    private static final String PENDING_SELF_CHECK = "selfcheckAnswers";
    private static final String PENDING_GROUP = "groupData";
    /* 复用规则抽取器判断用户是否在追问期间重新描述工种 */
    private static final com.cp.agent.extract.RuleBasedExtractor SLOT_RULES = new com.cp.agent.extract.RuleBasedExtractor();
    /* 群体报告是补数据流程，不是会话锁：只有出现人数、工时、佩戴率等要素才继续追问 */
    private static final Pattern GROUP_DATA_HINT = Pattern.compile(
            "\\d|佩戴率|平均工龄|接触粉尘|症状|干咳|胸闷|班组|工人|职工|人数");
    /* 带疑问词的请求视为换话题；只是格式不对的答复仍留在原流程里重新提示 */
    private static final Pattern TOPIC_SWITCH = Pattern.compile("什么是|怎么|为什么|如何|多久|哪些|吗|？|\\?");
    /* 补字段期间，若用户明显提出了另一个模块的任务，视为换话题（与 Router.RULES 的强信号对齐） */
    private static final Pattern NEW_INTENT = Pattern.compile(
            "培训|考试|考核|题库"
            + "|自查|自测|自我检查"
            + "|短视频|脚本|海报|顺口溜|班前会|宣传文案|宣教材料|宣教物料|宣传物料|生成物料"
            + "|(?:群体|人群).{0,6}(?:健康|风险|评估|分析|监测|报告)"
            + "|(?:班组|车间|矿上|厂里|全厂|队里|工区|项目部).{0,6}\\d{1,6}\\s*(?:名|位)?\\s*(?:人|工人|员工|职工)"
            + "|鼻夹|面罩|防尘面具|防颗粒物|纱布口罩|医用外科|医用口罩|一次性口罩"
            + "|什么是|科普|体检周期|检查周期|如何防护|怎么防护|如何预防|怎么预防|限值|容许浓度|标准值");
    private final AgentOperations orchestrator;
    private final RiskGradingService grading;
    private final SafetyGuard safety;
    private final SessionStore sessions;
    private final ChatRateLimiter limiter;
    private final ArchiveSink archives;
    private final ObjectProvider<MaterialJobs> materialJobs;

    public ChatService(AgentOperations orchestrator, RiskGradingService grading, SafetyGuard safety,
                       SessionStore sessions, ChatRateLimiter limiter, ArchiveSink archives,
                       ObjectProvider<MaterialJobs> materialJobs) {
        this.orchestrator = orchestrator;
        this.grading = grading;
        this.safety = safety;
        this.sessions = sessions;
        this.limiter = limiter;
        this.archives = archives;
        this.materialJobs = materialJobs;
    }

    public Reply chat(String sessionId, String message, String role) {
        Session session = sessions.get(sessionId);
        if (session != null && !limiter.allow(sessionId)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "请求过于频繁，请稍后再试。");
        }
        var blocked = orchestrator.checkInput(message);
        if (blocked != null) {
            return new Reply(sessionId, Intent.UNKNOWN, blocked);
        }

        if (session == null) {
            limiter.forgetExpiredWindows();
            // 采纳客户端提供的合法会话编号（Controller 已校验 UUID），保证多轮状态可续。
            session = sessionId == null ? sessions.create() : sessions.create(sessionId);
            limiter.allow(session.sessionId());
        }
        Reply[] result = new Reply[1];
        boolean updated = sessions.update(session.sessionId(), current -> {
            var turn = advance(current, message, role);
            var envelope = turn.envelope();
            if (RequestMetrics.degraded()) {
                var flags = new LinkedHashSet<>(envelope.safetyFlags());
                flags.add("degraded");
                envelope = copy(envelope, envelope.answer(), envelope.facts(), List.copyOf(flags));
            }
            if (archivable(turn.intent(), envelope)) {
                try {
                    archives.capture(current, turn.session(), turn.intent(), envelope, message);
                } catch (RuntimeException exception) {
                    org.slf4j.LoggerFactory.getLogger(ChatService.class)
                            .warn("档案旁路写入失败，类型={}", exception.getClass().getSimpleName());
                    var flags = new LinkedHashSet<>(envelope.safetyFlags());
                    flags.add("archive_failed");
                    envelope = copy(envelope, envelope.answer(), envelope.facts(), List.copyOf(flags));
                }
            }
            result[0] = new Reply(current.sessionId(), turn.intent(), envelope);
            return turn.session();
        });
        if (!updated) {
            throw new ApiException(HttpStatus.CONFLICT, "SESSION_EXPIRED", "会话已过期，请重新发起。");
        }
        return result[0];
    }

    private static boolean archivable(Intent intent, AgentEnvelope envelope) {
        var facts = envelope.facts();
        return switch (intent) {
            case RISK_ASSESS -> facts.containsKey("grade");
            case SELF_CHECK -> facts.containsKey("adviceLevel");
            case TRAINING -> "grading".equals(facts.get("mode")) || "record".equals(facts.get("mode"));
            case MATERIAL -> !facts.getOrDefault("templateId", "").isBlank() && !facts.containsKey("pendingField");
            default -> false;
        };
    }

    private Transition advance(Session session, String message, String role) {
        boolean switchTopic = TOPIC_SWITCH.matcher(message == null ? "" : message).find();
        if ("materialTemplate".equals(session.pendingField()) || "materialAudience".equals(session.pendingField())) {
            if (!switchTopic) {
                return materialTurn(session, orchestrator.continueMaterial(message, session.role(), session.materialRequest()));
            }
            // 用户换话题：清掉物料待补字段后重新路由
            Session reset = session.advance(session.role(), session.collectedSlots(), null,
                    session.unknownFields(), session.lastIntent()).withMaterial(null);
            return advance(reset, message, role);
        }
        if (PENDING_SELF_CHECK.equals(session.pendingField())) {
            if (!switchTopic) {
                return selfCheckTurn(session, session.role(), orchestrator.submitSelfCheck(message));
            }
            // 用户没有交答卷而是问别的：退出问卷，按新问题路由
            Session reset = session.advance(session.role(), session.collectedSlots(), null,
                    session.unknownFields(), session.lastIntent());
            return advance(reset, message, role);
        }
        if (PENDING_GROUP.equals(session.pendingField())) {
            if (!switchTopic || GROUP_DATA_HINT.matcher(message == null ? "" : message).find()) {
                return groupTurn(session, orchestrator.continueGroup(message, session.role(), session.groupData()));
            }
            // 用户换了话题：清掉补数据状态后重新按新问题路由，避免后续每句话都被当成群体数据
            Session reset = session.advance(session.role(), session.collectedSlots(), null,
                    session.unknownFields(), session.lastIntent()).withGroup(null);
            return advance(reset, message, role);
        }
        if (session.pendingField() != null) {
            var field = Arrays.stream(FollowUpField.values()).filter(item -> item.key.equals(session.pendingField()))
                    .findFirst().orElseThrow();
            if (FollowUpField.isUnknown(message)) {
                var unknown = new HashSet<>(session.unknownFields());
                unknown.add(field.key);
                return evaluate(session, session.role(), session.collectedSlots(), unknown, true);
            }
            RiskSlots slots = field.fill(session.collectedSlots(), message);
            if (slots == null && NEW_INTENT.matcher(message == null ? "" : message).find()) {
                // 用户在补字段期间提出全新任务（如「我想做培训考核」）：清掉待填状态，按新消息重新路由
                Session reset = session.advance(session.role(), session.collectedSlots(), null,
                        session.unknownFields(), session.lastIntent());
                return advance(reset, message, role);
            }
            if (slots == null) {
                // 答非所问时检查是否在重新描述工种（如“我想挖煤几年”），是则更新粉尘类型后重新分级
                String dust = SLOT_RULES.extract(message == null ? "" : message).dustType();
                if (dust == null || dust.equals(session.collectedSlots().dustType())) {
                    return new Transition(session, Intent.RISK_ASSESS,
                            addPrompt(orchestrator.assess(session.collectedSlots()), field, "这条暂时没识别出来。"));
                }
                var previous = session.collectedSlots();
                slots = new RiskSlots(dust, previous.freeSilicaPercent(), previous.measuredCtwa(),
                        previous.laborIntensity(), previous.years());
            }
            return evaluate(session, session.role(), slots, session.unknownFields(), false);
        }

        var turn = orchestrator.prepare(message, role == null ? session.role() : role, session.trainingProgress());
        if (turn.trainingProgress() != null) {
            var updated = session.advance(turn.role(), session.collectedSlots(), null, session.unknownFields(), turn.intent())
                    .withTraining(turn.trainingProgress());
            return new Transition(updated, turn.intent(), turn.envelope());
        }
        if (turn.groupData() != null) {
            return groupTurn(session, turn);
        }
        if (turn.materialRequest() != null) {
            return materialTurn(session, turn);
        }
        if (turn.intent() == Intent.SELF_CHECK && "selfcheck".equals(turn.envelope().agent())) {
            return selfCheckTurn(session, turn.role(), turn.envelope());
        }
        if (turn.slots() == null) {
            return new Transition(session.advance(turn.role(), session.collectedSlots(), null,
                    session.unknownFields(), turn.intent()), turn.intent(), turn.envelope());
        }
        return evaluate(session, turn.role(), turn.slots(), session.unknownFields(), false);
    }

    private Transition materialTurn(Session session, ChatOrchestrator.Turn turn) {
        if (turn.materialRequest() == null) return new Transition(session, turn.intent(), turn.envelope());
        String pending = turn.envelope().facts().get("pendingField");
        if ("materialGeneration".equals(pending)) {
            var job = materialJobs.getObject().submit(session.sessionId(), turn.materialRequest());
            var envelope = turn.envelope();
            var facts = new HashMap<>(envelope.facts());
            facts.put("materialJobId", job.requestId());
            var updated = session.advance(turn.role(), session.collectedSlots(), null, session.unknownFields(), turn.intent())
                    .withMaterial(null);
            return new Transition(updated, turn.intent(),
                    copy(envelope, "正在生成宣教物料，请稍候。", facts, envelope.safetyFlags()));
        }
        var updated = session.advance(turn.role(), session.collectedSlots(), pending, session.unknownFields(), turn.intent())
                .withMaterial(pending == null ? null : turn.materialRequest());
        return new Transition(updated, turn.intent(), turn.envelope());
    }

    private static Transition groupTurn(Session session, ChatOrchestrator.Turn turn) {
        String pending = turn.groupData().missing().isEmpty() ? null : PENDING_GROUP;
        var updated = session.advance(turn.role(), session.collectedSlots(), pending, session.unknownFields(),
                Intent.GROUP_REPORT).withGroup(turn.groupData());
        return new Transition(updated, Intent.GROUP_REPORT, turn.envelope());
    }

    private static Transition selfCheckTurn(Session session, String role, AgentEnvelope envelope) {
        String pending = "questions".equals(envelope.facts().get("stage")) ? PENDING_SELF_CHECK : null;
        var updated = session.advance(role, session.collectedSlots(), pending, session.unknownFields(), Intent.SELF_CHECK);
        return new Transition(updated, Intent.SELF_CHECK, envelope);
    }

    private Transition evaluate(Session session, String role, RiskSlots slots, Set<String> unknown, boolean justSkipped) {
        var eligible = new RiskSlots(unknown.contains("dustType") ? null : slots.dustType(),
                unknown.contains("freeSilicaPercent") ? null : slots.freeSilicaPercent(),
                unknown.contains("measuredCtwa") ? null : slots.measuredCtwa(),
                unknown.contains("laborIntensity") ? null : slots.laborIntensity(), slots.years());
        var envelope = orchestrator.assess(eligible);
        var missing = grading.grade(eligible.toRiskInput()).missingInputs();
        FollowUpField next = justSkipped ? null : Arrays.stream(FollowUpField.values())
                .filter(field -> missing.contains(field.key) && !unknown.contains(field.key)).findFirst().orElse(null);

        if (next != null) {
            envelope = addPrompt(envelope, next, "");
        } else if (justSkipped) {
            envelope = safety.check(copy(envelope,
                    "因缺检测数据或作业资料，暂时无法判定等级。已记录这项不清楚，本次会话不再追问。"
                            + envelope.answer(), envelope.facts(), envelope.safetyFlags()));
        }
        var updated = session.advance(role, eligible, next == null ? null : next.key, unknown, Intent.RISK_ASSESS);
        return new Transition(updated, Intent.RISK_ASSESS, envelope);
    }

    private AgentEnvelope addPrompt(AgentEnvelope envelope, FollowUpField field, String prefix) {
        var facts = new HashMap<>(envelope.facts());
        facts.put("pendingField", field.key);
        return safety.check(copy(envelope, envelope.answer() + prefix + field.prompt,
                java.util.Map.copyOf(facts), envelope.safetyFlags()));
    }

    private static AgentEnvelope copy(AgentEnvelope source, String answer, java.util.Map<String, String> facts,
                                      List<String> flags) {
        return new AgentEnvelope(source.agent(), answer, source.citations(), source.actions(), source.riskLevel(),
                source.disclaimer(), flags, facts);
    }

    private record Transition(Session session, Intent intent, AgentEnvelope envelope) {
    }

    public record Reply(String sessionId, Intent intent, AgentEnvelope envelope) {
    }
}
