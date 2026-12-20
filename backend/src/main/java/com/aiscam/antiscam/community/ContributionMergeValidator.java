package com.aiscam.antiscam.community;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The backend-owned schema and safety gate of the contribution merge boundary.
 *
 * <p>The model never defines the vocabulary of a frozen review: the diff field names, the direction keys, the scope
 * and the simulation modes are fixed here. The admitted material is re-sanitized before it may reach the model, and
 * every model-provided string - including the pre-change body of a diff - must be proven safe before a proposal or
 * review may be stored. Anything uncertain raises {@link ContributionMergeExecutor.MergeFailure}, so the
 * contribution stays traceable in a pending state instead of being fabricated, stored or rendered.</p>
 */
final class ContributionMergeValidator {
    static final Set<String> KINDS = Set.of("FACT", "ADAPTATION");
    static final Set<String> SCOPES = Set.of("CASE");
    static final Set<String> DIFF_FIELDS = Set.of("案例正文", "来源证据", "教学环节");
    static final Set<String> FACT_DIRECTIONS = Set.of("amount", "contact", "identity", "account", "timeline",
            "evidence", "wording");
    static final Set<String> ADAPTATION_DIRECTIONS = Set.of("identity-check", "amount-check", "contact-check",
            "evidence-check", "teaching");
    private static final Set<String> EVIDENCE_TYPES = Set.of("DOCUMENT", "LINK", "TESTIMONY", "TEACHING");
    private static final Set<String> MODES = Set.of("WATCH", "REVERSE");

    private ContributionMergeValidator() {}

    /**
     * Re-validates the authorized admitted material before it is handed to an external model. Every excerpt is
     * sanitized again; a stored excerpt or public link that cannot be proven safe keeps the job pending and the model
     * is never called with it.
     */
    static ContributionMergeModel.Input safeInput(CommunityRepository.AdmittedCase admitted, String contributionBody,
                                                  List<String> requestedRefs) {
        if (admitted == null) throw unsafe("案例材料不存在");
        var caseText = CommunityRedactor.sanitize(admitted.text());
        if (!caseText.safe()) throw unsafe("案例正文无法证明安全");
        var category = CommunityRedactor.sanitize(admitted.category());
        if (!category.safe()) throw unsafe("案例分类无法证明安全");
        List<CommunityViews.Source> evidence = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (var source : admitted.sources()) {
            if (source == null || source.id() == null || source.type() == null || !ids.add(source.id())) {
                throw unsafe("证据引用不完整");
            }
            if (!EVIDENCE_TYPES.contains(source.type())) throw unsafe("证据类型不在允许范围");
            var quote = CommunityRedactor.sanitize(source.quote());
            if (!quote.safe()) throw unsafe("证据摘要无法证明安全");
            String url = null;
            if (source.url() != null) {
                url = CommunityRedactor.publicUrl(source.url());
                if (url == null) throw unsafe("公开链接无法证明安全");
            }
            evidence.add(new CommunityViews.Source(source.id(), source.type(), quote.text(), url));
        }
        var contribution = CommunityRedactor.sanitize(contributionBody);
        if (!contribution.safe()) throw unsafe("补充正文无法证明安全");
        List<String> refs = requestedRefs == null ? List.of() : requestedRefs;
        if (refs.stream().anyMatch(id -> id == null || !ids.contains(id))) {
            throw unsafe("补充引用了未授权证据");
        }
        return new ContributionMergeModel.Input(admitted.topicId(), admitted.sourceVersionId(), category.text(),
                caseText.text(), evidence, contribution.text(), List.copyOf(refs));
    }

    /**
     * Validates every model draft against the backend-owned schema. All drafts are rejected as a whole if any draft
     * contains an undeclared field/direction, an unauthorized or tampered evidence excerpt, or a string that cannot
     * be proven safe - including the diff's pre-change body, which is never silently dropped.
     */
    static List<ContributionMergeModel.Draft> validate(List<ContributionMergeModel.Draft> drafts,
                                                       CommunityRepository.AdmittedCase admitted) {
        if (drafts == null || drafts.size() > 4) {
            throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT", "模型候选数量不合法");
        }
        Map<String, CommunityViews.Source> allowedSources = new HashMap<>();
        for (var source : admitted.sources()) {
            var quote = CommunityRedactor.sanitize(source.quote());
            if (!quote.safe()) throw unsafe("证据摘要无法证明安全");
            String url = null;
            if (source.url() != null) {
                url = CommunityRedactor.publicUrl(source.url());
                if (url == null) throw unsafe("公开链接无法证明安全");
            }
            allowedSources.put(source.id(), new CommunityViews.Source(source.id(), source.type(), quote.text(), url));
        }
        Set<String> directions = new HashSet<>();
        Set<String> texts = new HashSet<>();
        List<ContributionMergeModel.Draft> safeDrafts = new ArrayList<>();
        for (var draft : drafts) {
            if (draft != null) draft = normalize(draft);
            if (draft == null || !KINDS.contains(draft.kind()) || !SCOPES.contains(draft.scope())
                    || !allowsDirection(draft.kind(), draft.directionKey())
                    || draft.directionKey().length() > 64
                    || draft.mergedText() == null || draft.mergedText().isBlank()
                    || draft.mergedText().codePointCount(0, draft.mergedText().length()) > 16000
                    || draft.effect() == null || draft.effect().isBlank()
                    || draft.effect().codePointCount(0, draft.effect().length()) > 2000
                    || draft.evidence() == null
                    || draft.evidence().stream().anyMatch(source -> source == null || source.id() == null
                        || !allowedSources.containsKey(source.id()) || source.quote() == null
                        || source.quote().isBlank())
                    || draft.diff() == null || draft.diff().isEmpty() || draft.diff().size() > 50) {
                throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT", "模型候选结构或引用不合法");
            }
            var mergedText = CommunityRedactor.sanitize(draft.mergedText());
            var effect = CommunityRedactor.sanitize(draft.effect());
            if (!mergedText.safe() || !effect.safe()) {
                throw new ContributionMergeExecutor.MergeFailure("MODEL_OUTPUT_UNSAFE", "模型输出包含无法安全展示的内容");
            }
            if (!texts.add(mergedText.text())) {
                throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT", "不同候选不能复制同一段原文");
            }
            List<CommunityViews.Source> evidence = new ArrayList<>();
            for (var source : draft.evidence()) {
                var authorized = allowedSources.get(source.id());
                if (source.type() != null && !source.type().equals(authorized.type())) {
                    throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT",
                            "模型改写了授权证据类型");
                }
                var quote = CommunityRedactor.sanitize(source.quote());
                if (!quote.safe() || !quote.text().equals(authorized.quote())) {
                    throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT",
                            "模型证据摘要必须来自授权脱敏材料");
                }
                evidence.add(authorized);
            }
            List<CommunityViews.DiffView> diff = new ArrayList<>();
            for (var entry : draft.diff()) {
                if (entry == null || entry.field() == null || !DIFF_FIELDS.contains(entry.field())
                        || entry.after() == null
                        || entry.after().codePointCount(0, entry.after().length()) > 16000
                        || entry.before() != null && entry.before().codePointCount(0, entry.before().length()) > 16000) {
                    throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT", "模型差异结构不合法");
                }
                String before = null;
                if (entry.before() != null && !entry.before().isBlank()) {
                    var sanitizedBefore = CommunityRedactor.sanitize(entry.before());
                    if (!sanitizedBefore.safe()) {
                        throw new ContributionMergeExecutor.MergeFailure("MODEL_OUTPUT_UNSAFE",
                                "模型差异的修改前正文无法证明安全");
                    }
                    before = sanitizedBefore.text();
                }
                var sanitizedAfter = entry.after().isBlank() ? null : CommunityRedactor.sanitize(entry.after());
                if (sanitizedAfter != null && !sanitizedAfter.safe()) {
                    throw new ContributionMergeExecutor.MergeFailure("MODEL_OUTPUT_UNSAFE",
                            "模型差异包含无法安全展示的内容");
                }
                diff.add(new CommunityViews.DiffView(entry.field(), before, sanitizedAfter == null ? "" : sanitizedAfter.text()));
            }
            boolean concrete = diff.stream().anyMatch(entry -> entry.after() != null
                    && (entry.before() == null ? "" : entry.before()).strip()
                            .compareTo(entry.after().strip()) != 0);
            if (!concrete || mergedText.text().strip().equals(
                    CommunityRedactor.sanitize(admitted.text()).text().strip())) {
                throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT", "候选没有提出具体改动");
            }
            if ("ADAPTATION".equals(draft.kind())) {
                if (draft.applicableModes() == null || draft.applicableModes().isEmpty()
                        || draft.applicableModes().stream().anyMatch(mode -> mode == null || !MODES.contains(mode))) {
                    throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT",
                            "教学改编必须写明适用演练模式");
                }
            }
            if (!directions.add(draft.kind() + "|" + draft.directionKey())) {
                throw new ContributionMergeExecutor.MergeFailure("INVALID_MODEL_OUTPUT", "模型返回了重复方向");
            }
            var report = draft.assessment() == null ? ContributionMergeModel.Assessment.unverified() : draft.assessment();
            if (!Set.of("SUPPORTED", "CONFLICT", "UNVERIFIED", "NON_FACTUAL").contains(report.verification())
                    || !CommunityRedactor.sanitize(report.summary()).safe()
                    || report.disputes() == null || report.disputes().stream().anyMatch(value -> !CommunityRedactor.sanitize(value).safe())
                    || report.webSources() == null || report.webSources().stream().anyMatch(source ->
                        source.url() == null || CommunityRedactor.publicUrl(source.url()) == null
                        || !CommunityRedactor.sanitize(source.quote()).safe())) {
                throw new ContributionMergeExecutor.MergeFailure("MODEL_OUTPUT_UNSAFE", "核验说明无法安全展示");
            }
            // Generate the displayed comparison from the actual frozen base and the complete candidate.
            diff = List.of(new CommunityViews.DiffView("FACT".equals(draft.kind()) ? "案例正文" : "教学环节",
                    CommunityRedactor.display(admitted.text()), mergedText.text()));
            safeDrafts.add(new ContributionMergeModel.Draft(draft.kind(), draft.scope(), draft.directionKey(),
                    mergedText.text(), evidence, diff, effect.text(), draft.applicableModes(), report));
        }
        return safeDrafts;
    }

    private static ContributionMergeModel.Draft normalize(ContributionMergeModel.Draft draft) {
        String direction = draft.directionKey();
        if (Set.of("time", "date", "时间", "日期").contains(direction == null ? "" : direction)) direction = "timeline";
        if (Set.of("text", "措辞").contains(direction == null ? "" : direction)) direction = "wording";
        List<CommunityViews.DiffView> diff = draft.diff() == null ? null : draft.diff().stream().map(entry -> {
            if (entry == null) return null;
            String field = entry.field();
            if (Set.of("时间", "日期", "案发时间", "金额", "事实", "事实表述", "表述", "措辞").contains(field == null ? "" : field)) field = "案例正文";
            return new CommunityViews.DiffView(field, entry.before(), entry.after());
        }).toList();
        return new ContributionMergeModel.Draft(draft.kind(), draft.scope(), direction, draft.mergedText(), draft.evidence(),
                diff, draft.effect(), draft.applicableModes(), draft.assessment());
    }

    static boolean allowsDirection(String kind, String directionKey) {
        if (directionKey == null) return false;
        if ("FACT".equals(kind)) return FACT_DIRECTIONS.contains(directionKey);
        if ("ADAPTATION".equals(kind)) return ADAPTATION_DIRECTIONS.contains(directionKey);
        return false;
    }

    /** Prompt vocabulary for the real model boundary: the same backend-owned sets that validation enforces. */
    static String schemaPrompt() {
        return "directionKey 事实类只能取 " + String.join("/", FACT_DIRECTIONS.stream().sorted().toList())
                + "；教学类只能取 " + String.join("/", ADAPTATION_DIRECTIONS.stream().sorted().toList())
                + "；diff.field 只能取 " + String.join("/", DIFF_FIELDS)
                + "；scope 只能是 CASE；applicableModes 只能取 WATCH 或 REVERSE";
    }

    private static ContributionMergeExecutor.MergeFailure unsafe(String message) {
        return new ContributionMergeExecutor.MergeFailure("INPUT_UNSAFE_PENDING", message);
    }
}
