package com.aiscam.antiscam.community;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** DashScope search returns provider-supplied source URLs, never URLs invented by the merge model. */
@Component
public class CommunityWebSearch {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CommunityWebSearch.class);
    public record Result(String summary, List<CommunityViews.Source> sources, boolean searched) {}
    private final ObjectMapper mapper;
    private final String endpoint, apiKey, model;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public CommunityWebSearch(ObjectMapper mapper,
            @Value("${app.v4.community.web-search.endpoint:https://dashscope.aliyuncs.com/api/v1/services/aigc/text-generation/generation}") String endpoint,
            @Value("${app.v4.community.web-search.api-key:${QWEN_API_KEY:}}") String apiKey,
            @Value("${app.v4.community.web-search.model:qwen-plus}") String model) {
        this.mapper = mapper; this.endpoint = endpoint; this.apiKey = apiKey; this.model = model;
    }

    public Result search(ContributionMergeModel.Input input) {
        if (apiKey.isBlank()) return new Result("联网检索未配置，本次仅核对已有材料。", List.of(), false);
        try {
            String prompt = "核实下列已脱敏反诈案例的修改建议，特别区分案发时间、报道时间。不要猜测真实当事人身份。"
                    + "只使用检索到的公开依据，找不到对应案例时明确无法核实，不要把相似案例当作同案证据。\n原案例："
                    + input.caseText() + "\n修改建议：" + input.contributionText()
                    + "\n本案已有的已脱敏来源（优先核对这些原文，不能用相似案件替代）：" + input.evidence();
            var body = Map.of("model", model, "input", Map.of("messages", List.of(Map.of("role", "user", "content", prompt))),
                    "parameters", Map.of("enable_search", true, "enable_thinking", false, "result_format", "message", "max_tokens", 1800,
                            "search_options", Map.of("forced_search", true, "enable_source", true)));
            var request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofSeconds(45))
                    .header("Authorization", "Bearer " + apiKey).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Community search unavailable: HTTP {}",response.statusCode());
                return new Result("联网检索暂不可用，本次尚未完成独立核验。",List.of(),false);
            }
            var output = mapper.readTree(response.body()).path("output");
            var results = output.path("search_info").path("search_results");
            if (!results.isArray()) return new Result("服务未返回检索来源，本次未确认联网检索完成。", List.of(), false);
            List<CommunityViews.Source> sources = new ArrayList<>();
            if (results.isArray()) for (var result : results) {
                String url = CommunityRedactor.publicUrl(result.path("url").asText());
                var title = CommunityRedactor.sanitize(result.path("title").asText());
                if (url != null && title.safe() && sources.size() < 8) sources.add(
                        new CommunityViews.Source("WEB" + (sources.size() + 1), "LINK", title.text(), url));
            }
            String summary = output.path("choices").path(0).path("message").path("content").asText("");
            var safe = CommunityRedactor.sanitize(summary);
            return new Result(safe.safe() ? safe.text() : "检索摘要不可用，请成员查看公开来源。", List.copyOf(sources), true);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Result("联网检索中断，本次尚未完成独立核验。", List.of(), false);
        } catch (Exception ex) {
            log.warn("Community search unavailable: {}",ex.getClass().getSimpleName());
            return new Result("联网检索暂不可用，本次尚未完成独立核验。", List.of(), false);
        }
    }
}
