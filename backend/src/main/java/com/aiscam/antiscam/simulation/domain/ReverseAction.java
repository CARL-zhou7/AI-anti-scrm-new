package com.aiscam.antiscam.simulation.domain;

import com.aiscam.antiscam.content.domain.ScenarioCode;

public enum ReverseAction {
    SHARE_SAMPLE("发送虚构资料卡（演练样本，资料内容待核实）"),
    OPEN_DEMO("开通场内体验页（演练积分账户）"),
    SHOW_RETURN("向场内体验页记入 20 演练积分（演练收益）");

    public static final int RETURN_POINTS = 20;
    private final String displayText;

    ReverseAction(String displayText) { this.displayText = displayText; }

    public String displayText() { return displayText; }

    public boolean appliesTo(ScenarioCode scenario) {
        return this == SHARE_SAMPLE || scenario == ScenarioCode.TASK_REBATE || scenario == ScenarioCode.FAKE_INVESTMENT;
    }
}
