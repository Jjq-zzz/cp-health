package com.cp.agent.safety;

import com.cp.common.constant.Disclaimer;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.envelope.Citation;
import com.cp.common.enums.RiskLevel;

import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class SafetyGuard {
    private static final Pattern BLOCKED = Pattern.compile("确诊|(?:III|II|I|[一二三123])\\s*期|你患有|建议\\s*服用|服用[^。！？\\n]*药|保证治好|痊愈|包好");
    private static final Pattern NUMBER = Pattern.compile("\\d|[零〇一二两三四五六七八九十百千万]+\\s*(?:年|月|周|天|次|%|毫克|级|mg)");
    private static final String SAFE_REPLY = "本助手提供职业健康宣教。涉及个人病情、分期或用药，请携带相关资料到职业病诊断机构或医疗机构咨询。";

    public AgentEnvelope check(AgentEnvelope envelope) {
        if (blocked(envelope.answer())) {
            return blockedEnvelope();
        }
        var flags = new LinkedHashSet<String>();
        if (envelope.safetyFlags() != null) {
            flags.addAll(envelope.safetyFlags());
        }
        flags.add("no_diagnosis");
        List<Citation> citations = envelope.citations() == null ? List.of() : envelope.citations();
        if (citations.isEmpty() && envelope.answer() != null && NUMBER.matcher(normalize(envelope.answer())).find()) {
            flags.add("no_citation");
        }
        return new AgentEnvelope(envelope.agent(), envelope.answer(), citations, envelope.actions(),
                envelope.riskLevel(), Disclaimer.of(), List.copyOf(flags), envelope.facts());
    }

    public static void requireSafeModelOutput(String text) {
        if (blocked(text)) {
            throw new BlockedOutput();
        }
    }

    public AgentEnvelope blockedEnvelope() {
        return new AgentEnvelope("safety", SAFE_REPLY, List.of(), List.of(), RiskLevel.UNKNOWN,
                Disclaimer.of(), List.of("no_diagnosis", "blocked_output"), Map.of());
    }

    private static boolean blocked(String text) {
        return text != null && BLOCKED.matcher(normalize(text)).find();
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC);
    }

    public static final class BlockedOutput extends RuntimeException {
        private BlockedOutput() {
            super("模型输出触发安全规则");
        }
    }
}
