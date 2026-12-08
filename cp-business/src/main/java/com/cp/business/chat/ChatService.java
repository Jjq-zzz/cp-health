package com.cp.business.chat;

import com.cp.agent.ChatOrchestrator;
import com.cp.agent.extract.RiskSlots;
import com.cp.agent.risk.RiskGradingService;
import com.cp.agent.safety.SafetyGuard;
import com.cp.business.archive.ArchiveSink;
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
import java.util.Set;

@Service
public final class ChatService {
    private static final String PENDING_SELF_CHECK = "selfcheckAnswers";
    private final ChatOrchestrator orchestrator;
    private final RiskGradingService grading;
    private final SafetyGuard safety;
    private final SessionStore sessions;
    private final SessionRateLimiter limiter;
    private final ArchiveSink archives;

    public ChatService(ChatOrchestrator orchestrator, RiskGradingService grading, SafetyGuard safety,
                       SessionStore sessions, SessionRateLimiter limiter, ArchiveSink archives) {
        this.orchestrator = orchestrator;
        this.grading = grading;
        this.safety = safety;
        this.sessions = sessions;
        this.limiter = limiter;
        this.archives = archives;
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
        if ("materialTemplate".equals(session.pendingField()) || "materialAudience".equals(session.pendingField())) {
            return materialTurn(session, orchestrator.continueMaterial(message, session.role(), session.materialRequest()));
        }
        if (PENDING_SELF_CHECK.equals(session.pendingField())) {
            return selfCheckTurn(session, session.role(), orchestrator.submitSelfCheck(message));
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
            if (slots == null) {
                return new Transition(session, Intent.RISK_ASSESS,
                        addPrompt(orchestrator.assess(session.collectedSlots()), field, "这条暂时没识别出来。"));
            }
            return evaluate(session, session.role(), slots, session.unknownFields(), false);
        }

        var turn = orchestrator.prepare(message, role == null ? session.role() : role, session.trainingProgress());
        if (turn.trainingProgress() != null) {
            var updated = session.advance(turn.role(), session.collectedSlots(), null, session.unknownFields(), turn.intent())
                    .withTraining(turn.trainingProgress());
            return new Transition(updated, turn.intent(), turn.envelope());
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

    private static Transition materialTurn(Session session, ChatOrchestrator.Turn turn) {
        if (turn.materialRequest() == null) return new Transition(session, turn.intent(), turn.envelope());
        String pending = turn.envelope().facts().get("pendingField");
        var updated = session.advance(turn.role(), session.collectedSlots(), pending, session.unknownFields(), turn.intent())
                .withMaterial(pending == null ? null : turn.materialRequest());
        return new Transition(updated, turn.intent(), turn.envelope());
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
