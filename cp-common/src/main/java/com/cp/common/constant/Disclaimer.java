package com.cp.common.constant;

public final class Disclaimer {
    public static final String DISCLAIMER = "本系统基于大模型构建，所有结果仅供职业健康宣教参考，不作为医疗诊断依据。如需确诊，请前往正规职业病诊断机构。";

    private Disclaimer() {
    }

    public static String of() {
        return DISCLAIMER;
    }
}
