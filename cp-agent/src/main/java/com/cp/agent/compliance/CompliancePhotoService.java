package com.cp.agent.compliance;

import com.cp.agent.safety.SafetyGuard;
import com.cp.common.envelope.AgentEnvelope;

/**
 * 图片识别入口：先把照片转成现场描述，再交给规则引擎给出三段式结论。
 *
 * <p>没有配置视觉模型、模型调用失败或描述为空时，统一返回“请补充文字描述”的引导，
 * 不猜测图片内容，也不把模型自由文本直接展示给用户。
 */
public final class CompliancePhotoService {
    private static final int MAX_NOTE_LENGTH = 200;
    private static final int MAX_DESCRIPTION_LENGTH = 800;

    private final DustComplianceAgent agent;
    private final ComplianceVisionReader vision;
    private final SafetyGuard safety;

    public CompliancePhotoService(DustComplianceAgent agent, ComplianceVisionReader vision, SafetyGuard safety) {
        this.agent = agent;
        this.vision = vision;
        this.safety = safety;
    }

    public boolean visionConfigured() {
        return vision != null;
    }

    public AgentEnvelope analyze(byte[] image, String mediaType, String note) {
        if (vision == null || image == null || image.length == 0) {
            return safety.check(agent.needDescription());
        }
        String extra = limit(note, MAX_NOTE_LENGTH);
        try {
            String scene = vision.describe(mediaType, image, extra);
            String description = limit(scene, MAX_DESCRIPTION_LENGTH);
            if (description.isBlank()) {
                return safety.check(agent.needDescription());
            }
            return safety.check(agent.answer(extra.isBlank() ? description : description + "。" + extra));
        } catch (VisionUnavailableException | com.cp.agent.llm.LlmException exception) {
            return safety.check(agent.needDescription());
        }
    }

    private static String limit(String text, int max) {
        if (text == null) {
            return "";
        }
        String value = text.strip();
        return value.codePointCount(0, value.length()) > max
                ? value.substring(0, value.offsetByCodePoints(0, max)) : value;
    }
}
