package com.aiscam.antiscam.video.web;

import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Locale;
import java.util.regex.Pattern;

/** Parses the {@code KeyIn} body ({@code {"requestKey":"<uuid>"}}) shared by generate/share requests. */
final class VideoRequests {
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private VideoRequests() {}

    static String requestKey(String body, ObjectMapper mapper) {
        if (body == null || body.isBlank()) throw invalid("请求编号不能为空");
        JsonNode node;
        try {
            node = mapper.readTree(body);
        } catch (JsonProcessingException malformed) {
            throw invalid("请求内容格式不正确");
        }
        if (!node.isObject() || node.size() != 1 || !node.path("requestKey").isTextual()) {
            throw invalid("请求体只能包含 requestKey");
        }
        return uuid(node.get("requestKey").asText());
    }

    static String uuid(String raw) {
        String key = raw.toLowerCase(Locale.ROOT);
        if (!UUID.matcher(key).matches()) throw invalid("请求编号必须是 UUID");
        return key;
    }

    static ApiException invalid(String message) {
        return new ApiException(422, "VALIDATION_FAILED", message);
    }
}
