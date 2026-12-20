package com.aiscam.antiscam.community;

import com.aiscam.antiscam.agent.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CommunityCandidateModelTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ContributionMergeModel.Input input = new ContributionMergeModel.Input(1,2,"TASK_REBATE",
            "合成案例发生于2025年12月1日。", List.of(), "日期改成2025年12月2日。", List.of(), 19L);
    private static final String CANDIDATE = """
        {"assessment":{"verification":"CONFLICT","summary":"修改日期缺少公开依据，与原材料不同。","disputes":["需核对案发日期与报道日期。"]},
        "proposals":[{"kind":"FACT","scope":"CASE","directionKey":"time","mergedText":"合成案例发生于2025年12月2日。",
        "evidenceRefs":[],"diff":[{"field":"时间","before":"2025年12月1日","after":"2025年12月2日"}],"effect":"待集体评议"}]}
        """;

    @Test
    void frozenAssessmentRoundTripsStringIdsUnderTheStrictApplicationJsonPolicy() throws Exception {
        var strict = com.fasterxml.jackson.databind.json.JsonMapper.builder()
                .disable(com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
        var report = new ContributionMergeModel.Assessment("UNVERIFIED","等待成员核对。",List.of(),List.of(),false,"9007199254740993");
        String stored = strict.writeValueAsString(report);
        assertTrue(stored.contains("\"baseReviewId\":\"9007199254740993\""));
        assertEquals(report,strict.readValue(stored,ContributionMergeModel.Assessment.class));
    }

    @Test
    void ordinaryDisputedCorrectionBecomesACandidateWithAReportAndTheExactBase() {
        List<String> calls = new ArrayList<>();
        LlmClient client = request -> {
            calls.add(request.scriptKey());
            return request.scriptKey().equals("community-moderation")
                    ? "{\"verdict\":\"PASS\",\"reason\":\"正常纠错，可以讨论。\",\"needsSearch\":true}" : CANDIDATE;
        };
        var search = new CommunityWebSearch(mapper,"http://127.0.0.1:1","","qwen-plus");
        var draft = new LlmContributionMergeModel(client, mapper, search).merge(input).getFirst();
        assertEquals(List.of("community-moderation","community-merge"), calls);
        assertEquals("CONFLICT", draft.assessment().verification());
        assertEquals("19", draft.assessment().baseReviewId());
        assertFalse(draft.assessment().webSearched());
        assertTrue(draft.assessment().summary().contains("未配置"));
        assertEquals(1, draft.assessment().disputes().size());
    }

    @Test
    void rejectedAndHeldContentNeverCallsSearchOrGeneratesACandidate() {
        for (String verdict : List.of("REJECT","HOLD")) {
            List<String> calls = new ArrayList<>();
            var model = new LlmContributionMergeModel(request -> {
                calls.add(request.scriptKey());
                return "{\"verdict\":\"" + verdict + "\",\"reason\":\"疑似侮辱性内容。\"}";
            },mapper);
            var failure = assertThrows(ContributionMergeExecutor.MergeFailure.class, () -> model.merge(input));
            assertEquals(verdict.equals("REJECT") ? "CONTENT_REJECTED" : "CONTENT_REVIEW_REQUIRED", failure.code);
            assertEquals(List.of("community-moderation"), calls);
        }
    }
}
