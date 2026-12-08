package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.agent.AgentModels.AgentRole;
import com.aiscam.antiscam.agent.LlmClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Uses the existing OpenAI-compatible model client. The prompt never includes account identifiers; outputs are
 * re-validated here so a malformed response retries instead of changing submission state.
 */
@Component
class LlmCaseCheckModel implements CaseCheckModel {
    private final LlmClient llm;
    private final ObjectMapper mapper;

    LlmCaseCheckModel(LlmClient llm, ObjectMapper mapper) {
        this.llm = llm;
        this.mapper = mapper;
    }

    @Override
    public Content content(String text, List<Evidence> sources) {
        String raw = llm.completeJson(new LlmClient.LlmRequest(AgentRole.REPORT, contentPrompt(text, sources),
                0.1, 700, Duration.ofSeconds(40), 0, 1, "case-content"));
        JsonNode json = json(raw);
        String verdict = json.path("verdict").asText("").toUpperCase(Locale.ROOT);
        ContentVerdict parsed;
        try {
            parsed = ContentVerdict.valueOf(verdict);
        } catch (IllegalArgumentException ex) {
            throw invalid("内容检查返回了未知结论");
        }
        if (parsed == ContentVerdict.PENDING) throw invalid("内容检查没有给出结论");
        String reason = optionalText(json, "reason", 4000);
        List<String> refs = stringList(json, "quoteRefs", 20, 200);
        return new Content(parsed, reason, refs);
    }

    @Override
    public Completeness completeness(String text, List<Evidence> sources, List<String> answers, int round) {
        String raw = llm.completeJson(new LlmClient.LlmRequest(AgentRole.REPORT,
                completenessPrompt(text, sources, answers, round), 0.1, 900, Duration.ofSeconds(40), round, 1,
                "case-completeness"));
        JsonNode json = json(raw);
        JsonNode stars = json.path("stars");
        if (!stars.isIntegralNumber() || stars.intValue() < 1 || stars.intValue() > 5) {
            throw invalid("完整度检查必须返回 1 到 5 星");
        }
        List<String> missing = new ArrayList<>(stringList(json, "missing", 8, 300));
        String question = optionalText(json, "question", 500).replaceAll("\\s+", " ").strip();
        if (stars.intValue() >= 5) question = "";
        return new Completeness(stars.intValue(), List.copyOf(new LinkedHashSet<>(missing)), question);
    }

    private String contentPrompt(String text, List<Evidence> sources) {
        return """
                你是反诈教育案例的真实案例投稿内容检查器。只输出一个 JSON 对象，不要 Markdown。
                检查提交文本是否包含：可直接执行的诈骗操作步骤或话术模板、真实个人敏感信息（姓名加电话/证件/银行卡/住址）、
                侮辱诽谤、违法交易、与反诈教育无关的广告。不要因为题材是诈骗就拒绝；教学分析、受骗经过和防范提醒应当通过。
                结论只能是：
                - PASS：未发现上述问题；
                - REJECT：明确违规，必须退回；
                - HOLD：疑难、证据不足或可能涉及真实个人信息，需要人工复核。
                同时给出不超过 200 字的理由；如引用了来源，用来源编号 S1、S2 标注，不要复述敏感信息。
                输出格式：{"verdict":"PASS|REJECT|HOLD","reason":"...","quoteRefs":["S1"]}
                %s
                投稿正文（最多 16000 字）：
                %s
                """.formatted(sourceBlock(sources), text);
    }

    private String completenessPrompt(String text, List<Evidence> sources, List<String> answers, int round) {
        String answerBlock = answers.isEmpty() ? "（本轮没有对上一轮问题的回答）"
                : "投稿人对上一轮问题的回答（按顺序，可能是“跳过”或“未知”）：\n" + numbered(answers);
        return """
                你是反诈情景案例的完整性检查器。只输出一个 JSON 对象，不要 Markdown。
                从 1 到 5 星评价材料是否具备：明确场景、受骗过程、关键话术或证据、损失或金额信息、可提取的画像或防范规则。
                1-2 星表示关键事实缺失；3 星表示达到社区准入的最低完整度；4-5 星表示材料充分。
                没有提供任何来源时最高只能给 3 星。最多指出 3 个缺失点，每个不超过 60 字。
                低于 5 星时，只提出一个最关键、最能补齐材料的追问，不超过 80 字并以问号结尾；已回答或被跳过的内容不要重复问。
                当前是第 %d 轮追问，最多 5 轮；如果材料已足够，question 返回空字符串。
                输出格式：{"stars":3,"missing":["..."],"question":"..."}
                %s
                投稿正文（最多 16000 字）：
                %s
                %s
                """.formatted(round, sourceBlock(sources), text, answerBlock);
    }

    private static String sourceBlock(List<Evidence> sources) {
        if (sources.isEmpty()) return "来源：无（因此最高 3 星）";
        var builder = new StringBuilder("来源（编号供引用）：\n");
        for (int i = 0; i < sources.size(); i++) {
            var source = sources.get(i);
            String quote = source.quote() == null ? "" : source.quote();
            if (quote.length() > 2000) quote = quote.substring(0, 2000);
            builder.append('S').append(i + 1).append(' ').append(source.type()).append("：").append(quote).append('\n');
        }
        return builder.toString();
    }

    private static String numbered(List<String> values) {
        var builder = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            String value = values.get(i);
            builder.append(i + 1).append(". ").append(value.isBlank() ? "（跳过）" : value).append('\n');
        }
        return builder.toString();
    }

    private JsonNode json(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.startsWith("```")) {
            int newline = value.indexOf('\n');
            value = newline < 0 ? "" : value.substring(newline + 1).strip();
            if (value.endsWith("```")) value = value.substring(0, value.length() - 3).strip();
        }
        if (value.isEmpty() || value.length() > 32_000) throw invalid("模型没有返回可用的 JSON");
        try {
            JsonNode node = mapper.readTree(value);
            if (node == null || !node.isObject()) throw invalid("模型返回的不是 JSON 对象");
            return node;
        } catch (JsonProcessingException ex) {
            throw invalid("模型返回的 JSON 无法解析");
        }
    }

    private static String optionalText(JsonNode json, String field, int max) {
        JsonNode node = json.path(field);
        if (node.isMissingNode() || node.isNull()) return "";
        if (!node.isTextual()) throw invalid("模型返回的 " + field + " 不是文本");
        String value = node.asText().strip();
        if (value.codePointCount(0, value.length()) > max) throw invalid("模型返回的 " + field + " 过长");
        return value;
    }

    private static List<String> stringList(JsonNode json, String field, int maxItems, int maxLength) {
        JsonNode node = json.path(field);
        if (node.isMissingNode() || node.isNull()) return List.of();
        if (!node.isArray()) throw invalid("模型返回的 " + field + " 不是数组");
        var values = new ArrayList<String>();
        for (JsonNode item : node) {
            if (!item.isTextual()) throw invalid("模型返回的 " + field + " 含非文本项");
            String value = item.asText().strip();
            if (value.isEmpty() || value.codePointCount(0, value.length()) > maxLength) {
                throw invalid("模型返回的 " + field + " 含无效项");
            }
            values.add(value);
            if (values.size() > maxItems) throw invalid("模型返回的 " + field + " 项过多");
        }
        return values;
    }

    private static CaseCheckFailure invalid(String message) {
        return new CaseCheckFailure("MODEL_OUTPUT_INVALID", message, true);
    }
}
