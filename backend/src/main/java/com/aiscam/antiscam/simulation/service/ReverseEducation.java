package com.aiscam.antiscam.simulation.service;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.content.domain.ScenarioCode;
import com.aiscam.antiscam.content.web.dto.AvatarRef;
import com.aiscam.antiscam.content.web.dto.ScenarioView;
import com.aiscam.antiscam.content.web.dto.ScammerView;
import com.aiscam.antiscam.content.web.dto.VictimView;
import com.aiscam.antiscam.simulation.domain.ReverseEnding;
import com.aiscam.antiscam.simulation.snapshot.ConfigurationSnapshots.ConfigurationView;
import java.text.Normalizer;
import java.util.List;
import java.util.regex.Pattern;

/** Only public, fictional context is shared with the reverse rehearsal client or its dialogue agent. */
public final class ReverseEducation {
    private static final Pattern PRIVATE_DATA = Pattern.compile(
            "(?iu)@|https?|www\\.|(?:[a-z0-9-]+\\.)+[a-z]{2,}|(?:\\p{Nd}[\\p{Z}\\p{P}]*){7}"
            + "|(?:微信号|手机号|电话号码|银行卡号|验证码|身份证号)\\h*[:：]|[\\p{Cc}\\p{Cf}]");
    private static final List<String> REPLIES = List.of(
            "我想先确认现有信息。", "我还有疑问。", "这部分能再解释一下吗？", "我想自己核实一下。",
            "我明白你的意思了。", "我们可以继续谈。", "我想再考虑一下。", "这件事我先不答应。",
            "我暂时不作决定。", "我想先聊到这里。");
    private static final List<String> ENDINGS = List.of(
            "我决定结束这次交流。", "这次交流到此为止。", "我不再继续这次交流了。");

    private ReverseEducation() {}

    public static boolean safeText(String value) {
        return value != null && !PRIVATE_DATA.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)).find();
    }

    public static String replyChoices() {
        return String.join(" ", REPLIES) + " " + String.join(" ", ENDINGS);
    }

    public static boolean safeReply(String line) {
        return line != null && (REPLIES.contains(line) || explicitEnd(line));
    }

    public static boolean explicitEnd(String line) {
        return line != null && ENDINGS.contains(line);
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

    public static String lesson(int roundNo, ReverseEnding ending, String reply) {
        if (roundNo == ReverseEnding.MAX_ROUNDS)
            return "本轮达到演练上限。尚未确认的事项保持原状。";
        if (ending == ReverseEnding.END && explicitEnd(reply))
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

    public static String hint(ScenarioCode scenario, int roundNo) {
        if (roundNo == 2) return "区分对话里的说法与已经确认的事实。";
        if (roundNo == 3) return "留意哪些事项仍待确认，并尊重对方暂缓或结束交流的决定。";
        return switch (scenario) {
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
                "收到联络的虚构人物", "人物可以提出疑问、核实信息、拒绝请求或结束交流。",
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static String publicName(String value, String fallback) {
        return safeText(value) ? value : fallback;
    }

    public static ConfigurationView configuration(ConfigurationView snapshot, boolean communityExperience) {
        var scene = communityExperience ? snapshot.scenario() : scenario(snapshot.scenario().id(), snapshot.scenario().code());
        return new ConfigurationView(scene,
                portrait(snapshot.scammer()), portrait(snapshot.victim()));
    }

    public record Portrait(String id, AvatarRef avatar, AvatarRef speakingAvatar, String name, Integer age, String gender,
            String identity, String description) {}
    public record PublicConfiguration(ScenarioView scenario, Portrait scammer, Portrait victim) {}

    public static Portrait publicPortrait(ScammerView p) {
        return new Portrait(p.id(), p.avatar(), p.speakingAvatar(), publicName(p.name(), "联络人"), p.age(), p.gender(),
                "情景联络人", "你为这位虚构联络人撰写台词。");
    }

    public static Portrait publicPortrait(VictimView p) {
        return new Portrait(p.id(), p.avatar(), p.speakingAvatar(), publicName(p.name(), "来访者"), p.age(), p.gender(),
                "收到联络的虚构人物", "人物可以提出疑问、核实信息、拒绝请求或结束交流。");
    }

    public static PublicConfiguration publicConfiguration(ConfigurationView configuration) {
        return new PublicConfiguration(configuration.scenario(), publicPortrait(configuration.scammer()),
                publicPortrait(configuration.victim()));
    }
}
