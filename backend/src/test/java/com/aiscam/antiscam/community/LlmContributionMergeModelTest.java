package com.aiscam.antiscam.community;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aiscam.antiscam.community.ContributionMergeModel.Draft;
import com.aiscam.antiscam.community.ContributionMergeModel.Input;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The merge model boundary must stay strict about authorized material but tolerant about the source label form a
 * real model echoes back. The browser acceptance run exercised this with a model that answers {@code S5} while the
 * admitted source id is {@code 5}.
 */
class LlmContributionMergeModelTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmContributionMergeModel model = new LlmContributionMergeModel(request -> "{}", mapper);

    private Input input() {
        return new Input(1L, 2L, "刷单返利诈骗", "脱敏案例正文",
                List.of(new CommunityViews.Source("5", "TESTIMONY", "脱敏证据片段", null)), "志愿者补充", List.of());
    }

    @Test
    void acceptsSourceLabelFormAndNormalizesToTheAdmittedId() {
        String raw = """
                {"proposals":[{"kind":"ADAPTATION","scope":"CASE","directionKey":"identity-check",
                "mergedText":"教学改编：先核对身份再转账","evidenceRefs":["S5"],
                "diff":[{"field":"教学环节","before":"直接转账","after":"先核对身份"}],
                "effect":"适用于观看与反向演练","applicableModes":["WATCH","REVERSE"]}]}
                """;
        List<Draft> drafts = model.parse(raw, input());
        assertEquals(1, drafts.size());
        assertEquals("5", drafts.get(0).evidence().get(0).id());
        assertEquals(List.of("WATCH", "REVERSE"), drafts.get(0).applicableModes());
    }

    @Test
    void appliesSmallDatePatchesWithoutRegeneratingTheWholeCase() {
        var base = new Input(1,2,"TASK_REBATE","合成案例发生于2025年12月1日，其余经过不变。",List.of(),"更正日期",List.of());
        String patch = """
            {"proposals":[{"kind":"FACT","scope":"CASE","directionKey":"timeline","evidenceRefs":[],
            "diff":[{"field":"时间","before":"2025年12月1日","after":"2025年12月2日"}],"effect":"日期修正"}]}
            """;
        assertEquals("合成案例发生于2025年12月2日，其余经过不变。",model.parse(patch,base).getFirst().mergedText());
        String emptyFullText = patch.replace("\"kind\":\"FACT\"", "\"mergedText\":\"\",\"kind\":\"FACT\"");
        assertEquals("合成案例发生于2025年12月2日，其余经过不变。",model.parse(emptyFullText,base).getFirst().mergedText());
        var ambiguous = new Input(1,2,"TASK_REBATE","2025年12月1日发生，记录又写2025年12月1日。",List.of(),"更正日期",List.of());
        assertEquals("BASE_TEXT_MISMATCH",assertThrows(ContributionMergeExecutor.MergeFailure.class,()->model.parse(patch,ambiguous)).code);
    }

    @Test
    void keepsFactProposalsWithoutSimulationModes() {
        String raw = """
                {"proposals":[{"kind":"FACT","scope":"CASE","directionKey":"amount",
                "mergedText":"该案例的损失金额应为 8000 元","evidenceRefs":["5"],
                "diff":[{"field":"金额","before":"未写明","after":"8000 元"}],
                "effect":"作为固定事实版本"}]}
                """;
        List<Draft> drafts = model.parse(raw, input());
        assertEquals("FACT", drafts.get(0).kind());
        assertTrue(drafts.get(0).applicableModes().isEmpty());
    }

    @Test
    void rejectsEvidenceThatWasNotPartOfTheAuthorizedAdmission() {
        String raw = """
                {"proposals":[{"kind":"FACT","scope":"CASE","directionKey":"x",
                "mergedText":"替换文本","evidenceRefs":["99"],
                "diff":[{"field":"事实","before":"a","after":"b"}],"effect":"e"}]}
                """;
        var failure = assertThrows(ContributionMergeExecutor.MergeFailure.class, () -> model.parse(raw, input()));
        assertEquals("MODEL_OUTPUT_INVALID", failure.code);
    }

    @Test
    void allowsAnEmptyProposalListForContributionsWithoutMergeableMaterial() {
        assertTrue(model.parse("{\"proposals\":[]}", input()).isEmpty());
    }

    @Test
    void rejectsNonJsonOutputSoTheJobStaysPendingInsteadOfFabricatingAMerge() {
        var failure = assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> model.parse("not json at all", input()));
        assertEquals("MODEL_OUTPUT_INVALID", failure.code);
    }
}
