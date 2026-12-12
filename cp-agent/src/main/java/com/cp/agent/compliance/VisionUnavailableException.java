package com.cp.agent.compliance;

/** 视觉模型未配置或不可用。上层据此退回文字描述识别，而不是直接失败。 */
public final class VisionUnavailableException extends RuntimeException {
    public VisionUnavailableException(String message) {
        super(message);
    }
}
