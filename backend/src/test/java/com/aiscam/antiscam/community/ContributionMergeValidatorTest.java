package com.aiscam.antiscam.community;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic cases for the backend-owned merge schema and the model-boundary re-validation. */
class ContributionMergeValidatorTest {
    private static final CommunityRepository.AdmittedCase ADMITTED = new CommunityRepository.AdmittedCase(1L, 2L, 3L,
            4L, "刷单返利诈骗", "合成案例：对方要求垫付保证金，并留下了联系电话 13812345678。", 4, false,
            List.of(new CommunityViews.Source("5", "TESTIMONY", "对方昵称任务专员，收款账号 6222020200112233445。",
                    "https://news.example.com/report/1")), Instant.EPOCH);

    private static ContributionMergeModel.Draft draft(String kind, String direction, String field, String before,
                                                      String after) {
        return new ContributionMergeModel.Draft(kind, "CASE", direction, "合成归并后的案例正文。",
                List.of(new CommunityViews.Source("5", "TESTIMONY", "对方昵称任务专员，收款账号 6222020200112233445。",
                        "https://news.example.com/report/1")),
                List.of(new CommunityViews.DiffView(field, before, after)), "补充事实依据", List.of());
    }

    @Test
    void masksSafeContactDetailsBeforeMaterialIsSentToTheModel() {
        var input = ContributionMergeValidator.safeInput(ADMITTED, "补充：对方另一个号码 13900003333。",
                List.of("5"));
        assertFalse(input.caseText().contains("13812345678"), "案例正文进入模型前必须脱敏");
        assertTrue(input.contributionText().contains("****"), "补充正文进入模型前必须脱敏");
        assertFalse(input.evidence().getFirst().quote().contains("6222020200112233445"), "证据摘要进入模型前必须脱敏");
        assertEquals("https://news.example.com/report/1", input.evidence().getFirst().url());
    }

    @Test
    void refusesToSendStoredEvidenceThatCannotBeProvenSafe() {
        var unsafe = new CommunityRepository.AdmittedCase(1L, 2L, 3L, 4L, "刷单返利诈骗", "合成案例正文。", 4, false,
                List.of(new CommunityViews.Source("5", "TESTIMONY", "我叫王五，可以作证。", null)), Instant.EPOCH);
        var failure = assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> ContributionMergeValidator.safeInput(unsafe, "补充线索。", List.of("5")));
        assertEquals("INPUT_UNSAFE_PENDING", failure.code, "不安全证据不得发往模型");
    }

    @Test
    void refusesToSendAnUnauthorizedEvidenceReference() {
        var failure = assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> ContributionMergeValidator.safeInput(ADMITTED, "补充线索。", List.of("99")));
        assertEquals("INPUT_UNSAFE_PENDING", failure.code);
    }

    @Test
    void rejectsUnsafeDiffBeforeInsteadOfDroppingIt() {
        var failure = assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> ContributionMergeValidator.validate(List.of(draft("FACT", "amount", "案例正文",
                        "我叫王五，卡号 6222020200112233445", "对方改用数字货币收款。")), ADMITTED));
        assertEquals("MODEL_OUTPUT_UNSAFE", failure.code, "修改前正文不安全时必须整体拒绝，不得静默丢弃");
    }

    @Test
    void rejectsUndeclaredDiffFieldsAndDirectionKeys() {
        var unknownField = assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> ContributionMergeValidator.validate(List.of(draft("FACT", "amount", "自由字段", null,
                        "对方改用数字货币收款。")), ADMITTED));
        assertEquals("INVALID_MODEL_OUTPUT", unknownField.code, "字段名必须来自后端定义");
        var unknownDirection = assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> ContributionMergeValidator.validate(List.of(draft("FACT", "free-form", "案例正文", null,
                        "对方改用数字货币收款。")), ADMITTED));
        assertEquals("INVALID_MODEL_OUTPUT", unknownDirection.code, "方向键必须来自后端定义");
        var publicScope = assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> ContributionMergeValidator.validate(List.of(new ContributionMergeModel.Draft("FACT", "PUBLIC",
                        "amount", "合成归并后的案例正文。", List.of(ADMITTED.sources().getFirst()),
                        List.of(new CommunityViews.DiffView("案例正文", null, "对方改用数字货币收款。")),
                        "补充事实依据", List.of())), ADMITTED));
        assertEquals("INVALID_MODEL_OUTPUT", publicScope.code, "社区归并不得产出公共画像范围");
    }

    @Test
    void rejectsFabricatedOrUnsafeEvidenceSummaries() {
        var tampered = new ContributionMergeModel.Draft("FACT", "CASE", "amount", "合成归并后的案例正文。",
                List.of(new CommunityViews.Source("5", "TESTIMONY", "对方昵称任务专员。", null)),
                List.of(new CommunityViews.DiffView("案例正文", null, "对方改用数字货币收款。")),
                "补充事实依据", List.of());
        var failure = assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> ContributionMergeValidator.validate(List.of(tampered), ADMITTED));
        assertEquals("INVALID_MODEL_OUTPUT", failure.code, "证据摘要只能原样来自授权材料");

        var unsafe = new ContributionMergeModel.Draft("FACT", "CASE", "amount", "合成归并后的案例正文。",
                List.of(new CommunityViews.Source("5", "TESTIMONY", "我叫王五，愿意作证。", null)),
                List.of(new CommunityViews.DiffView("案例正文", null, "对方改用数字货币收款。")),
                "补充事实依据", List.of());
        assertEquals("INVALID_MODEL_OUTPUT", assertThrows(ContributionMergeExecutor.MergeFailure.class,
                () -> ContributionMergeValidator.validate(List.of(unsafe), ADMITTED)).code);
    }

    @Test
    void acceptsBackendDefinedDraftAndMasksItsDiff() {
        var draft = new ContributionMergeModel.Draft("ADAPTATION", "CASE", "teaching", "新增核对身份环节，拨打 13600004444 核实。",
                List.of(new CommunityViews.Source("5", "TESTIMONY", "对方昵称任务专员，收款账号 6222020200112233445。",
                        "https://news.example.com/report/1")),
                List.of(new CommunityViews.DiffView("教学环节", "原案例只展示转账要求",
                        "新增核对身份环节，拨打 13600004444 核实。")),
                "补充事实依据", List.of("WATCH", "REVERSE"));
        var drafts = ContributionMergeValidator.validate(List.of(draft), ADMITTED);
        assertEquals(1, drafts.size());
        assertEquals("教学环节", drafts.getFirst().diff().getFirst().field());
        assertFalse(drafts.getFirst().diff().getFirst().after().contains("13600004444"), "模型输出的号码必须脱敏");
        assertTrue(drafts.getFirst().diff().getFirst().after().contains("****"));
    }

    @Test
    void acceptsDateAliasesAndAdditionsWithoutRequiringAnUnrelatedCitation() {
        var date = new ContributionMergeModel.Draft("FACT", "CASE", "time", "案发日期调整为2025年12月2日。",
                List.of(), List.of(new CommunityViews.DiffView("时间", "2025年12月1日", "2025年12月2日")),
                "时间纠错，待成员核对", List.of());
        var normalized = ContributionMergeValidator.validate(List.of(date), ADMITTED).getFirst();
        assertEquals("timeline", normalized.directionKey());
        assertEquals("案例正文", normalized.diff().getFirst().field());
        assertEquals(CommunityRedactor.display(ADMITTED.text()), normalized.diff().getFirst().before());
        var addition = new ContributionMergeModel.Draft("FACT", "CASE", "timeline", "案例增加时间：当日晚上。", List.of(),
                List.of(new CommunityViews.DiffView("时间", null, "当日晚上")), "补充时间", List.of());
        assertEquals(1, ContributionMergeValidator.validate(List.of(addition), ADMITTED).size());
    }
}
