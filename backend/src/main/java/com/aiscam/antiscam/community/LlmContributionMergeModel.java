package com.aiscam.antiscam.community;

import com.aiscam.antiscam.agent.AgentModels.AgentRole;
import com.aiscam.antiscam.agent.LlmClient;
import com.aiscam.antiscam.agent.LlmClient.LlmRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Real model boundary of the community contribution merge.
 *
 * <p>Only the admitted, redacted case text and its redacted sources together with the volunteer's contribution are
 * sent to the existing model adapter. The model must return concrete proposals (or none): a fact correction needs a
 * concrete diff, and a teaching adaptation additionally needs the simulation modes it applies to. A failed or
 * invalid call raises, so the job stays pending and can be retried; nothing is fabricated locally.</p>
 */
public final class LlmContributionMergeModel implements ContributionMergeModel {
    private static final String PROMPT_HEADER = """
            你是反诈案例社区的事实归并助手。只根据下面这份已经脱敏、已获授权的案例材料与志愿者补充，判断是否真的有
            需要单独评议的具体改动。禁止补充材料中不存在的身份、联系方式、账号或证据，禁止复述隐私信息。
            输出严格 JSON（不要 Markdown 代码块）：{"proposals":[...]}。proposals 可以为空数组。
            每个 proposal 字段：kind 只能是 FACT 或 ADAPTATION；""" + ContributionMergeValidator.schemaPrompt()
                + """
            ；mergedText 为归并后的完整文本（不超过 16000 字）；evidenceRefs 为引用到的证据 id 数组（证据以 [S5] 标注时填数字 5，
            也接受 S5 形式，且只能原样引用给定证据，不得改写或新增）；diff 为至少一条 {field,before,after} 的可见差异，
            before 是修改前原文、after 是修改后文本，均不得包含被禁止的隐私信息；effect 为通过后的影响说明（不超过 2000 字）；
            applicableModes 仅教学改编填写，取值 WATCH 或 REVERSE。
            规则：没有具体改动就返回空数组；不同候选不能复制同一段原文；FACT 必须有具体事实修正/补充；
            ADAPTATION 必须真的提出教学改编写法并写明适用模式；不要为同一内容同时开事实票和改编票。
            """;

    private final LlmClient llm;
    private final ObjectMapper mapper;

    public LlmContributionMergeModel(LlmClient llm, ObjectMapper mapper) {
        this.llm = llm;
        this.mapper = mapper;
    }

    @Override
    public List<Draft> merge(Input input) {
        String raw = llm.completeJson(new LlmRequest(AgentRole.REPORT, prompt(input), 0.1, 1200,
                Duration.ofSeconds(40), 0, 1, "community-merge"));
        return parse(raw, input);
    }

    String prompt(Input input) {
        StringBuilder prompt = new StringBuilder(PROMPT_HEADER).append("\n案例分类：").append(input.category())
                .append("\n案例正文（已脱敏）：\n").append(input.caseText()).append("\n\n可用证据（已脱敏）：\n");
        if (input.evidence().isEmpty()) {
            prompt.append("（无来源，仍可讨论，但不得表述为已核实事实）\n");
        } else {
            for (var source : input.evidence()) {
                prompt.append("[S").append(source.id()).append("] (").append(source.type()).append(") ")
                        .append(source.quote()).append('\n');
            }
        }
        prompt.append("\n志愿者补充正文：\n").append(input.contributionText());
        if (input.requestedRefs() != null && !input.requestedRefs().isEmpty()) {
            prompt.append("\n志愿者明确引用的证据 id：").append(String.join(",", input.requestedRefs()));
        }
        prompt.append("\n请给出 proposals JSON。");
        return prompt.toString();
    }

    List<Draft> parse(String raw, Input input) {
        if (raw == null || raw.isBlank()) {
            throw new ContributionMergeExecutor.MergeFailure("MODEL_OUTPUT_EMPTY", "模型返回为空");
        }
        try {
            String text = raw.strip();
            if (text.startsWith("```")) {
                int firstNewline = text.indexOf('\n');
                int lastFence = text.lastIndexOf("```");
                if (firstNewline < 0 || lastFence <= firstNewline) {
                    throw new IllegalArgumentException("fence");
                }
                text = text.substring(firstNewline + 1, lastFence).strip();
            }
            JsonNode root = mapper.readTree(text);
            JsonNode proposals = root.path("proposals");
            if (!proposals.isArray()) {
                throw new IllegalArgumentException("proposals");
            }
            if (proposals.size() > 2) {
                throw new IllegalArgumentException("too many proposals");
            }
            List<Draft> drafts = new ArrayList<>();
            for (JsonNode node : proposals) {
                drafts.add(draft(node, input));
            }
            return drafts;
        } catch (ContributionMergeExecutor.MergeFailure failure) {
            throw failure;
        } catch (Exception ex) {
            throw new ContributionMergeExecutor.MergeFailure("MODEL_OUTPUT_INVALID", "模型候选 JSON 不合法");
        }
    }

    private Draft draft(JsonNode node, Input input) {
        String kind = requiredText(node, "kind");
        String scope = requiredText(node, "scope");
        String directionKey = requiredText(node, "directionKey");
        String mergedText = requiredText(node, "mergedText");
        String effect = requiredText(node, "effect");
        var evidence = new LinkedHashSet<String>();
        JsonNode refs = node.path("evidenceRefs");
        if (refs.isArray()) {
            refs.forEach(ref -> evidence.add(ref.asText()));
        }
        var allowed = new LinkedHashSet<String>();
        input.evidence().forEach(source -> allowed.add(source.id()));
        var normalized = new LinkedHashSet<String>();
        for (String rawId : evidence) {
            // The prompt labels sources as [S<id>]; a real model may echo that label, so accept both forms.
            String id = rawId != null && rawId.matches("[Ss]\\d+") ? rawId.substring(1) : rawId;
            if (!allowed.contains(id)) {
                throw new ContributionMergeExecutor.MergeFailure("MODEL_OUTPUT_INVALID", "模型引用了未授权证据");
            }
            normalized.add(id);
        }
        var selected = input.evidence().stream().filter(source -> normalized.contains(source.id())).toList();
        List<CommunityViews.DiffView> diff = new ArrayList<>();
        JsonNode diffs = node.path("diff");
        if (diffs.isArray()) {
            for (JsonNode item : diffs) {
                diff.add(new CommunityViews.DiffView(requiredText(item, "field"),
                        item.hasNonNull("before") ? item.get("before").asText() : null,
                        item.hasNonNull("after") ? item.get("after").asText() : null));
            }
        }
        List<String> modes = new ArrayList<>();
        JsonNode modeNode = node.path("applicableModes");
        if (modeNode.isArray()) {
            modeNode.forEach(mode -> modes.add(mode.asText()));
        }
        return new Draft(kind, scope, directionKey, mergedText, selected, diff, effect, modes);
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new ContributionMergeExecutor.MergeFailure("MODEL_OUTPUT_INVALID", "缺少字段 " + field);
        }
        return value.asText();
    }
}
