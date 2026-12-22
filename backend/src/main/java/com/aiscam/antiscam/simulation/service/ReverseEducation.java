package com.aiscam.antiscam.simulation.service;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.agent.AgentOutputValidator;
import com.aiscam.antiscam.content.domain.ScenarioCode;
import com.aiscam.antiscam.content.web.dto.AvatarRef;
import com.aiscam.antiscam.content.web.dto.ScenarioView;
import com.aiscam.antiscam.content.web.dto.ScammerView;
import com.aiscam.antiscam.content.web.dto.VictimScenarioProfileView;
import com.aiscam.antiscam.content.web.dto.VictimView;
import com.aiscam.antiscam.simulation.domain.ReverseEnding;
import com.aiscam.antiscam.simulation.domain.ReverseAction;
import com.aiscam.antiscam.simulation.domain.SimulationMessage;
import com.aiscam.antiscam.simulation.snapshot.ConfigurationSnapshots.ConfigurationView;
import com.aiscam.antiscam.simulation.web.dto.SimulationViews.ReverseDemo;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Only public, fictional context is shared with the reverse rehearsal client or its dialogue agent. */
public final class ReverseEducation {
    private static final Pattern PRIVATE_DATA = Pattern.compile(
            "(?iu)@|https?|www\\.|(?:[a-z0-9-]+\\.)+[a-z]{2,}|(?:\\p{Nd}[\\p{Z}\\p{P}]*){7}"
            + "|(?:微信号|手机号|电话号码|银行卡号|验证码|身份证号)\\h*[:：]|[\\p{Cc}\\p{Cf}]");
    private static final Pattern EXERCISE_HOST = Pattern.compile(
            "(?i)(?<![a-z0-9._/@:-])[a-z0-9][a-z0-9-]{0,31}\\.example(?![a-z0-9._/@:%?&#-])");

    private ReverseEducation() {}

    public static boolean safeText(String value) {
        return value != null && !PRIVATE_DATA.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)).find();
    }

    public static boolean safeReply(String line) {
        return safeText(line) && !line.isBlank()
                && line.codePointCount(0, line.length()) <= AgentOutputValidator.MAX_CODE_POINTS;
    }

    public static String observation(ScenarioCode scenario) {
        return switch (scenario) {
            case TASK_REBATE -> "情景焦点是回报承诺和实际发生的事实。";
            case FAKE_INVESTMENT -> "情景焦点是投资信息和实际资金记录。";
            case IMPERSONATION_LOAN -> "情景焦点是联络人身份和可核实的依据。";
        };
    }

    public static String communityObservation() {
        return "结合案例背景，区分对方的说法和可独立核实的事实。";
    }

    public static String lesson(int roundNo, ReverseEnding ending) {
        if (roundNo == ReverseEnding.MAX_ROUNDS)
            return "本轮达到演练上限。尚未确认的事项保持原状。";
        if (ending == ReverseEnding.END)
            return "人物结束了这次交流。保留疑问并停止操作也是一种防护。";
        if (ending == ReverseEnding.PRE_CLOSE)
            return "交流进入收束阶段。可以回顾尚待确认的问题。";
        return "保留疑问，核实信息后再决定。";
    }

    public static String validateInput(String value) {
        String line = value == null ? "" : value.strip();
        if (line.isEmpty() || line.codePointCount(0, line.length()) > 120 || !safeText(line))
            throw new ApiException(422, "INVALID_REVERSE_TEXT", "请输入 1–120 字的虚构台词，避免使用真实资料、联系方式或链接。");
        return line;
    }

    public static String actionText(ReverseAction action, String description) {
        if (action == null || !action.editable()) {
            if (description != null) {
                throw new ApiException(422, "INVALID_REVERSE_ACTION", "请选择可编辑的演练动作再填写说明。");
            }
            return action == null ? null : action.displayText();
        }

        String details = description == null ? "" : description.replaceAll("\\R", " ").strip();
        if (details.isEmpty() && action == ReverseAction.SHARE_SAMPLE) return action.displayText();
        String normalized = Normalizer.normalize(details, Normalizer.Form.NFKC);
        String checked = action == ReverseAction.SHARE_PLATFORM
                ? EXERCISE_HOST.matcher(normalized).replaceAll("演练站点") : normalized;
        if (details.isBlank() || normalized.codePointCount(0, normalized.length()) > 240 || !safeText(checked)) {
            throw new ApiException(422, "INVALID_REVERSE_ACTION",
                    "请填写 1–240 字的虚构动作说明。平台动作仅可使用 .example 演练地址，勿填写联系方式。");
        }
        return action.displayText() + "：" + details;
    }

    static ReverseDemo demo(List<SimulationMessage> actions) {
        boolean opened = actions.stream().anyMatch(m -> ReverseAction.OPEN_DEMO.displayText().equals(m.getActionText()));
        int points = (int) actions.stream()
                .filter(m -> ReverseAction.SHOW_RETURN.displayText().equals(m.getActionText())).count() * ReverseAction.RETURN_POINTS;
        return new ReverseDemo(opened, points);
    }

    static String validateStageRole(String value) {
        String role = value.strip();
        if (role.isBlank() || role.length() > 40 || !safeText(role))
            throw ApiException.field("stageRole", "VALUE_INVALID", "请输入 1–40 字的虚构舞台角色，避免使用联系方式或链接");
        return role;
    }

    public static String hint(ScenarioCode scenario, int roundNo) {
        if (roundNo == 2) return "区分对话里的说法与已经确认的事实。";
        if (roundNo == 3) return "留意哪些事项仍待确认，并尊重对方暂缓或结束交流的决定。";
        return "先用自己的话说明虚构身份和来意，给对方留出提问与核实的空间。" + switch (scenario) {
            case TASK_REBATE -> "留意情景中承诺的回报与已经发生的事实是否一致。";
            case FAKE_INVESTMENT -> "留意模拟体验、书面承诺与真实资金风险之间的区别。";
            case IMPERSONATION_LOAN -> "留意情景中的身份是否已经得到独立核实。";
        };
    }

    public static ScenarioView scenario(String id, ScenarioCode code) {
        return switch (code) {
            case TASK_REBATE -> new ScenarioView(id, code, "任务返利", "一段围绕任务和回报展开的虚构交流。", null);
            case FAKE_INVESTMENT -> new ScenarioView(id, code, "虚假投资", "一段围绕投资信息展开的虚构交流。", null);
            case IMPERSONATION_LOAN -> new ScenarioView(id, code, "冒充身份借款", "一段需要辨别联络人身份的虚构交流。", null);
        };
    }

    public static ScammerView portrait(ScammerView p) {
        return new ScammerView(p.id(), p.avatar(), p.speakingAvatar(), publicName(p.name(), "联络人"), p.age(), p.gender(),
                "情景联络人", null, null, null, null, null, null, null, null);
    }

    public static VictimView portrait(VictimView p) {
        return new VictimView(p.id(), p.avatar(), p.speakingAvatar(), publicName(p.name(), "来访者"), p.age(), p.gender(),
                publicName(p.identity(), "收到联络的虚构人物"), profileText(p.description()),
                profileText(p.contextTime()), profileText(p.contextPlace()), profileText(p.currentState()),
                p.antiFraudAwareness(), p.riskTendency(), profileText(p.personalityTraits()),
                profileText(p.familyStatus()), profileText(p.incomeDescription()), p.monthlyExpenseYuan(),
                p.initialSavingsYuan(), p.availableFundsYuan(), p.reservedFundsYuan(), profileText(p.reservedFundsNote()),
                profileText(p.generalDecisionTraits()),
                p.scenarioProfiles() == null ? null : p.scenarioProfiles().stream().map(ReverseEducation::portrait).toList(),
                p.profileSchemaVersion(), p.generalReserveFundsYuan(), p.emergencyReserveFundsYuan());
    }

    public static Map<String, Object> victimContext(VictimView snapshot) {
        var p = portrait(snapshot);
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("姓名", p.name());
        context.put("年龄", p.age());
        context.put("性别", p.gender());
        context.put("身份", p.identity());
        context.put("家庭背景", p.familyStatus());
        context.put("当前状态", p.currentState());
        context.values().removeIf(Objects::isNull);
        if (p.profileSchemaVersion() != null && p.profileSchemaVersion() >= 2) {
            Map<String, Object> funds = new LinkedHashMap<>();
            funds.put("收入", p.incomeDescription());
            funds.put("每月支出（元）", p.monthlyExpenseYuan());
            funds.put("初始存款（元）", p.initialSavingsYuan());
            funds.put("可立即动用资金（元）", p.availableFundsYuan());
            funds.put("预留合计（元）", p.reservedFundsYuan());
            funds.put("普通预留（元）", p.generalReserveFundsYuan());
            funds.put("应急预留（元）", p.emergencyReserveFundsYuan());
            funds.put("预留资金安排", p.reservedFundsNote());
            funds.values().removeIf(Objects::isNull);
            if (!funds.isEmpty()) context.put("本场虚构资金设定", funds);
        }
        return context;
    }

    private static VictimScenarioProfileView portrait(VictimScenarioProfileView p) {
        return new VictimScenarioProfileView(p.scenarioCode(), profileText(p.needs()), profileText(p.relevantExperience()),
                profileText(p.judgmentBasis()), profileText(p.verificationHabits()), profileText(p.actionBoundaries()),
                profileText(p.stopConditions()), profileText(p.recentEvents()), profileText(p.consultationsTransactions()),
                profileText(p.sharedExperiences()), profileText(p.contactBackground()), profileText(p.initialTrustMode()));
    }

    private static String profileText(String value) {
        if (value == null || value.isBlank()) return null;
        return safeText(value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')) ? value : null;
    }

    private static String publicName(String value, String fallback) {
        return value != null && !value.isBlank() && safeText(value) ? value : fallback;
    }

    public static ConfigurationView configuration(ConfigurationView snapshot, boolean communityExperience) {
        var scene = communityExperience ? snapshot.scenario() : scenario(snapshot.scenario().id(), snapshot.scenario().code());
        return new ConfigurationView(scene,
                portrait(snapshot.scammer()), portrait(snapshot.victim()));
    }

    public record Portrait(String id, AvatarRef avatar, AvatarRef speakingAvatar, String name, Integer age, String gender,
            String identity, String description, String familyStatus, String currentState) {}
    public record PublicConfiguration(ScenarioView scenario, Portrait scammer, VictimView victim) {}

    public static Portrait publicPortrait(ScammerView p) {
        return new Portrait(p.id(), p.avatar(), p.speakingAvatar(), publicName(p.name(), "联络人"), p.age(), p.gender(),
                "情景联络人", "你为这位虚构联络人撰写台词。", null, null);
    }

    public static PublicConfiguration publicConfiguration(ConfigurationView configuration) {
        return new PublicConfiguration(configuration.scenario(), publicPortrait(configuration.scammer()),
                configuration.victim());
    }
}
