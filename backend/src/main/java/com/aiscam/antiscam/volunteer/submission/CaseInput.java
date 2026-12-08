package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

record CaseInput(String category, String baseVersionId, String text, List<Source> sources,
                 boolean amountSpecified, Long reportedAmountYuan, String requestKey,
                 Long transcriptId, List<String> answers) {
    record Source(String type, String locator, String quote) {}

    static CaseInput parse(JsonNode body, boolean revision) {
        fields(body, revision
                ? Set.of("baseVersionId", "text", "sources", "answers", "requestKey", "reportedAmountYuan")
                : Set.of("category", "text", "sources", "requestKey", "reportedAmountYuan", "transcriptId"));
        String key = text(body, "requestKey").toLowerCase(Locale.ROOT);
        if (!key.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid();
        String category = null;
        String base = null;
        Long transcriptId = null;
        List<String> answers = List.of();
        if (revision) {
            base = text(body, "baseVersionId");
            if (!base.matches("[1-9][0-9]{0,19}") || !body.path("answers").isArray()) throw invalid();
            var parsed = new ArrayList<String>();
            for (JsonNode item : body.get("answers")) {
                if (!item.isTextual()) throw invalid();
                String answer = item.asText().strip();
                if (answer.isEmpty() || answer.codePointCount(0, answer.length()) > 4000
                        || answer.codePoints().anyMatch(c -> c >= 0xd800 && c <= 0xdfff)) throw invalid();
                parsed.add(answer);
            }
            if (parsed.size() > 5) throw invalid();
            answers = List.copyOf(parsed);
        } else {
            category = text(body, "category").strip();
            if (!validCategory(category)) throw invalid();
            JsonNode transcript = body.path("transcriptId");
            if (!transcript.isMissingNode() && !transcript.isNull()) {
                if (!transcript.isIntegralNumber() || !transcript.canConvertToLong()
                        || transcript.longValue() < 1) throw invalid();
                transcriptId = transcript.longValue();
            }
        }
        if (!body.path("sources").isArray() || body.get("sources").size() > 20) throw invalid();
        var sources = new ArrayList<Source>();
        for (JsonNode source : body.get("sources")) {
            fields(source, Set.of("type", "locator", "quote"));
            String type = text(source, "type");
            if (!Set.of("DOCUMENT", "LINK", "TESTIMONY", "TEACHING").contains(type)) throw invalid();
            sources.add(new Source(type, source.has("locator") ? text(source, "locator") : null, text(source, "quote")));
        }
        JsonNode amount = body.path("reportedAmountYuan");
        Long yuan = null;
        if (!amount.isMissingNode() && !amount.isNull()) {
            if (!amount.isIntegralNumber() || !amount.canConvertToLong()
                    || amount.longValue() < 0 || amount.longValue() > 4294967295L) throw invalid();
            yuan = amount.longValue();
        }
        return new CaseInput(category, base, text(body, "text"), List.copyOf(sources), !amount.isMissingNode(), yuan, key,
                transcriptId, answers);
    }

    private static boolean validCategory(String value) {
        int length = value.codePointCount(0, value.length());
        return length >= 2 && length <= 32
                && value.codePoints().noneMatch(c -> Character.isISOControl(c) || c == '\n' || c == '\r');
    }

    private static void fields(JsonNode node, Set<String> allowed) {
        if (!node.isObject() || !allowed.containsAll(node.properties().stream().map(Map.Entry::getKey).toList())) {
            throw invalid();
        }
    }

    private static String text(JsonNode node, String field) {
        String value = node.path(field).textValue();
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > 16000
                || value.codePoints().anyMatch(c -> c >= 0xd800 && c <= 0xdfff)) throw invalid();
        return value;
    }

    private static ApiException invalid() {
        return new ApiException(422, "VALIDATION_FAILED", "请检查诈骗场景、正文、来源、整元金额、语音转写和修订信息");
    }

    byte[] fingerprint(ObjectMapper mapper) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(this));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("无法生成投稿摘要", ex);
        }
    }
}
