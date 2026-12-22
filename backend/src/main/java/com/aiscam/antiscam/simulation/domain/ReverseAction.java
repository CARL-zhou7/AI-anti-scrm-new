package com.aiscam.antiscam.simulation.domain;

import com.aiscam.antiscam.content.domain.ScenarioCode;

public enum ReverseAction {
    SHARE_SAMPLE("发送虚构资料卡（演练样本，资料内容待核实）", true),
    SHARE_FEEDBACK("展示虚构群聊反馈", true),
    SHARE_PLATFORM("提供虚构平台说明", true),
    CUSTOM("自定义场内动作", true),
    OPEN_DEMO("开通场内体验页（演练积分账户）", false),
    SHOW_RETURN("向场内体验页记入 20 演练积分（演练收益）", false);

    public static final int RETURN_POINTS = 20;
    private final String displayText;
    private final boolean editable;

    ReverseAction(String displayText, boolean editable) {
        this.displayText = displayText;
        this.editable = editable;
    }

    public String displayText() { return displayText; }
    public boolean editable() { return editable; }

    public boolean appliesTo(ScenarioCode scenario) {
        return editable || scenario == ScenarioCode.TASK_REBATE || scenario == ScenarioCode.FAKE_INVESTMENT;
    }
}
