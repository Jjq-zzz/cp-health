package com.cp.agent.compliance;

/** 图片转现场描述的最小接口。实现可接视觉大模型，也可在测试中手写替身。 */
@FunctionalInterface
public interface ComplianceVisionReader {

    /**
     * @param mediaType 图片 MIME 类型，如 image/jpeg
     * @param image     图片原始字节
     * @param note      用户补充说明，可为空
     * @return 中文现场描述，至少覆盖口罩类型、鼻夹、口鼻遮盖和现场扬尘
     */
    String describe(String mediaType, byte[] image, String note);
}
