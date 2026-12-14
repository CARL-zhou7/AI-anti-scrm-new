package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import com.aiscam.antiscam.volunteer.submission.SubmissionAccess;
import com.aiscam.antiscam.volunteer.submission.SubmissionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Community feed, frozen detail, same-case comments, likes and explicit contributions. */
@Service
public class CommunityService {
    public record CommentInput(String text) {}

    public record ContributionInput(String baseVersionId, String text, List<String> sourceRefs,
                                    String sourceCommentId, String requestKey) {}

    private static final String MERGE_KIND = "COMMUNITY_MERGE";
    private static final String COMMENT_SCOPE = "COMMUNITY_COMMENTS|createdAtDesc,idDesc";
    private static final String CASE_SCOPE = "COMMUNITY|admittedAtDesc,idDesc";

    private final SubmissionAccess access;
    private final CommunityRepository community;
    private final ReviewRepository reviews;
    private final ObjectMapper mapper;
    private final SignedCursor cursors = new SignedCursor();
    private final CommunityConfig.ReviewClock clock;

    public CommunityService(SubmissionAccess access, CommunityRepository community, ReviewRepository reviews,
                            ObjectMapper mapper, CommunityConfig.ReviewClock clock) {
        this.access = access;
        this.community = community;
        this.reviews = reviews;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CommunityViews.CasePage list(Account account, String category, String cursor, int limit) {
        access.account(account, false, true);
        if (limit < 1 || limit > 100 || category != null && !validCategory(category)) {
            throw new ApiException(400, "INVALID_REQUEST", "请检查分类和分页参数");
        }
        String scope = CASE_SCOPE + "|" + (category == null ? "" : category);
        Instant before = null;
        long beforeId = 0;
        if (cursor != null) {
            String[] key = cursors.decode(scope, account.id(), cursor)
                    .orElseThrow(ApiException::invalidCursor).split(":");
            before = Instant.ofEpochMilli(Long.parseLong(key[0]));
            beforeId = Long.parseLong(key[1]);
        }
        var rows = community.feed(category, before, beforeId, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            next = cursors.encode(scope, account.id(), last.admittedAt().toEpochMilli() + ":" + last.id());
        }
        return new CommunityViews.CasePage(rows.stream().limit(limit).map(this::view).toList(), next);
    }

    @Transactional(readOnly = true)
    public CommunityViews.CaseDetailView detail(Account account, String id, String versionId) {
        long userId = access.account(account, false, true);
        long topicId = parseId(id);
        var admitted = community.admittedByTopic(topicId).orElseThrow(ApiException::notFound);
        if (versionId != null && parseId(versionId) != admitted.sourceVersionId()) throw ApiException.notFound();
        return detailView(admitted, userId);
    }

    @Transactional(readOnly = true)
    public CommunityViews.CommentPage comments(Account account, String id, String cursor, int limit) {
        access.account(account, false, true);
        long topicId = parseId(id);
        requireAdmitted(topicId);
        if (limit < 1 || limit > 100) throw new ApiException(400, "INVALID_REQUEST", "分页大小必须在 1 到 100 之间");
        String scope = COMMENT_SCOPE + "|" + topicId;
        Instant after = null;
        long afterId = 0;
        if (cursor != null && !cursor.isBlank()) {
            String[] key = cursors.decode(scope, account.id(), cursor)
                    .orElseThrow(ApiException::invalidCursor).split(":");
            after = Instant.ofEpochMilli(Long.parseLong(key[0]));
            afterId = Long.parseLong(key[1]);
        }
        var rows = community.comments(topicId, after, afterId, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            next = cursors.encode(scope, account.id(), last.createdAt().toEpochMilli() + ":" + last.id());
        }
        return new CommunityViews.CommentPage(rows.stream().limit(limit)
                .map(row -> new CommunityViews.CommentView(Long.toString(row.id()), Long.toString(row.authorId()),
                        commentText(row), row.createdAt())).toList(), next);
    }

    /**
     * Comments are checked again on read: rows written before the redaction policy, or ones an operator hid, can
     * never render their original text. Unsafe material degrades to a placeholder instead.
     */
    private String commentText(CommunityRepository.CommentRow row) {
        if (!row.visible()) {
            return CommunityRedactor.PENDING_DISPLAY;
        }
        return CommunityRedactor.display(row.body());
    }

    @Transactional
    public CommunityViews.CommentView addComment(Account account, String id, JsonNode body) {
        long userId = access.account(account, true, true);
        long topicId = parseId(id);
        requireAdmitted(topicId);
        CommentInput input = parse(body, CommentInput.class);
        String text = validText(input == null ? null : input.text());
        CommunityRedactor.Sanitized sanitized = CommunityRedactor.sanitize(text);
        Instant now = clock.now();
        if (!sanitized.safe()) {
            // Uncertain safety: keep the raw text out of storage, pages and the model boundary; the comment waits
            // for a safety review and only a placeholder is ever returned.
            long commentId = community.insertComment(topicId, userId, "", "PENDING", now);
            community.insertAudit(userId, "USER", "COMMUNITY_COMMENT_PENDING", "community_comment:" + commentId,
                    "NONE", "PENDING", sanitized.reason(), requestId(commentId), now);
            return new CommunityViews.CommentView(Long.toString(commentId), Long.toString(userId),
                    CommunityRedactor.PENDING_DISPLAY, now);
        }
        long commentId = community.insertComment(topicId, userId, sanitized.text(), "VISIBLE", now);
        community.insertAudit(userId, "USER", "COMMUNITY_COMMENT", "community_comment:" + commentId,
                "NONE", "CREATED", "同案评论", requestId(commentId), now);
        return new CommunityViews.CommentView(Long.toString(commentId), Long.toString(userId), sanitized.text(), now);
    }

    @Transactional
    public CommunityViews.LikeView like(Account account, String id, boolean active) {
        long userId = access.account(account, true, true);
        long topicId = parseId(id);
        requireAdmitted(topicId);
        if (active) {
            community.insertLike(topicId, userId, clock.now());
        } else {
            community.deleteLike(topicId, userId);
        }
        return new CommunityViews.LikeView(active, community.likeCount(topicId));
    }

    @Transactional
    public CommunityViews.ContributionView contribute(Account account, String id, JsonNode body) {
        long userId = access.account(account, true, true);
        long topicId = parseId(id);
        var admitted = community.admittedByTopic(topicId).orElseThrow(ApiException::notFound);
        ContributionInput input = parse(body, ContributionInput.class);
        if (input == null) throw invalidBody();
        long baseVersionId = parseId(input.baseVersionId());
        if (baseVersionId != admitted.sourceVersionId()) {
            throw new ApiException(409, "VERSION_CONFLICT", "基础版本已变化，请刷新后重试");
        }
        String text = validText(input.text());
        if (input.requestKey() == null || !input.requestKey()
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new ApiException(422, "VALIDATION_FAILED", "requestKey 必须是标准 UUID");
        }
        List<String> refs = input.sourceRefs() == null ? List.of() : List.copyOf(input.sourceRefs());
        Set<String> allowed = new HashSet<>();
        admitted.sources().forEach(source -> allowed.add(source.id()));
        for (String ref : refs) {
            if (ref == null || !allowed.contains(ref)) {
                throw new ApiException(422, "VALIDATION_FAILED", "引用的来源不在当前脱敏材料中");
            }
        }
        Long sourceCommentId = null;
        if (input.sourceCommentId() != null && !input.sourceCommentId().isBlank()) {
            sourceCommentId = parseId(input.sourceCommentId());
            var comment = community.comment(sourceCommentId).filter(row -> row.topicId() == topicId)
                    .orElseThrow(ApiException::notFound);
            if (comment.authorId() != userId) {
                throw new ApiException(403, "FORBIDDEN", "只能转交本人在同一案例下的评论");
            }
            if (!comment.visible()) {
                throw new ApiException(409, "STATE_CONFLICT", "该评论待安全复核，暂不能转交");
            }
        }
        CommunityRedactor.Sanitized sanitized = CommunityRedactor.sanitize(text);
        String actor = "USER:" + userId;
        String operation = "POST /cases/" + topicId + "/contributions";
        byte[] hash = fingerprint(input);
        var receipt = community.receipt(actor, operation, input.requestKey());
        if (receipt.isPresent()) {
            if (!MessageDigest.isEqual(hash, receipt.get().hash())) {
                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "该请求编号已用于其他补充内容");
            }
            long previous = parseContributionRef(receipt.get().resultRef());
            return contributionView(community.contribution(previous).orElseThrow(ApiException::notFound));
        }
        if (sourceCommentId != null && community.contributionByComment(sourceCommentId).isPresent()) {
            throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "该评论已转交，同一评论不能重复提交补充");
        }
        Instant now = clock.now();
        if (!sanitized.safe()) {
            // The supplement may be handed to an external model later, so unsafe input is never stored raw, never
            // sent to the model and never becomes material: it waits for an operator in a traceable pending state.
            long contributionId = community.insertContribution(topicId, admitted.sourceVersionId(), baseVersionId,
                    userId, "", refs, sourceCommentId, now);
            community.updateContribution(contributionId, "QUEUED", "INPUT_UNSAFE_PENDING", null, now);
            community.insertReceipt(actor, operation, input.requestKey(), hash, "contribution:" + contributionId, now);
            community.insertAudit(userId, "USER", "COMMUNITY_CONTRIBUTION_PENDING",
                    "community_contribution:" + contributionId, "NONE", "PENDING", sanitized.reason(),
                    input.requestKey(), now);
            return new CommunityViews.ContributionView(Long.toString(contributionId), null, "QUEUED");
        }
        long contributionId = community.insertContribution(topicId, admitted.sourceVersionId(), baseVersionId,
                userId, sanitized.text(), refs, sourceCommentId, now);
        long jobId = community.insertJob(MERGE_KIND, "contribution:" + contributionId,
                "contribution:" + contributionId, now);
        community.updateContribution(contributionId, "QUEUED", null, jobId, now);
        community.insertReceipt(actor, operation, input.requestKey(), hash, "contribution:" + contributionId, now);
        community.insertAudit(userId, "USER", "COMMUNITY_CONTRIBUTION", "community_contribution:" + contributionId,
                "NONE", "QUEUED", sourceCommentId == null ? "主动补充" : "转交本人同案评论", input.requestKey(), now);
        return new CommunityViews.ContributionView(Long.toString(contributionId), Long.toString(jobId), "QUEUED");
    }

    private CommunityViews.ContributionView contributionView(CommunityRepository.ContributionRow row) {
        return new CommunityViews.ContributionView(Long.toString(row.id()),
                row.jobId() == null ? null : Long.toString(row.jobId()), row.status());
    }

    private void requireAdmitted(long topicId) {
        if (community.admittedByTopic(topicId).isEmpty()) throw ApiException.notFound();
    }

    private CommunityViews.CaseView view(CommunityRepository.AdmittedCase admitted) {
        return new CommunityViews.CaseView(Long.toString(admitted.topicId()),
                Long.toString(admitted.sourceVersionId()), admitted.category(), admitted.text(), "PASS",
                admitted.stars(), List.of(), List.of(), "COMMUNITY", safeSources(admitted.sources()),
                admitted.unsourced());
    }

    /**
     * A stored evidence excerpt is re-checked on every render: a legacy or unsafe row degrades to the review
     * placeholder and a public link is re-gated, so the page never echoes material the policy cannot prove safe.
     */
    private static List<CommunityViews.Source> safeSources(List<CommunityViews.Source> sources) {
        List<CommunityViews.Source> safe = new java.util.ArrayList<>();
        for (var source : sources) {
            var quote = CommunityRedactor.sanitize(source.quote());
            String url = source.url() == null ? null : CommunityRedactor.publicUrl(source.url());
            safe.add(new CommunityViews.Source(source.id(), source.type(),
                    quote.safe() ? quote.text() : CommunityRedactor.PENDING_DISPLAY, url));
        }
        return safe;
    }

    private CommunityViews.CaseDetailView detailView(CommunityRepository.AdmittedCase admitted, long userId) {
        return new CommunityViews.CaseDetailView(Long.toString(admitted.topicId()),
                Long.toString(admitted.sourceVersionId()), admitted.category(), admitted.text(), "PASS",
                admitted.stars(), List.of(), List.of(), "COMMUNITY", safeSources(admitted.sources()),
                admitted.unsourced(),
                community.likeCount(admitted.topicId()), community.commentCount(admitted.topicId()),
                community.liked(admitted.topicId(), userId));
    }

    private <T> T parse(JsonNode body, Class<T> type) {
        if (body == null || !body.isObject()) throw invalidBody();
        try {
            return mapper.treeToValue(body, type);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw invalidBody();
        }
    }

    private String validText(String value) {
        if (value == null || value.isBlank()) {
            throw new ApiException(422, "VALIDATION_FAILED", "内容不能为空");
        }
        if (value.codePointCount(0, value.length()) > 16000) {
            throw new ApiException(422, "VALIDATION_FAILED", "内容不能超过 16000 个字符");
        }
        return value;
    }

    private byte[] fingerprint(ContributionInput input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(input));
        } catch (Exception ex) {
            throw new IllegalStateException("cannot fingerprint contribution", ex);
        }
    }

    private long parseContributionRef(String ref) {
        if (ref == null || !ref.startsWith("contribution:")) throw ApiException.dataInconsistent("补充记录引用无效");
        return parseId(ref.substring("contribution:".length()));
    }

    private static String requestId(long id) {
        return "community-" + Long.toString(id);
    }

    private static final java.util.Set<String> CATEGORY_CODES = java.util.Set.of(
            "TASK_REBATE", "FAKE_INVESTMENT", "IMPERSONATION_LOAN");

    /**
     * Module 1 submits user-facing Chinese category labels (see frontend categories), while the
     * V4 contract names the three category codes. Accept either form; the value is only an exact
     * bounded filter parameter, never interpolated into SQL.
     */
    private static boolean validCategory(String category) {
        if (CATEGORY_CODES.contains(category)) return true;
        int length = category.codePointCount(0, category.length());
        return length >= 2 && length <= 32 && !category.isBlank();
    }

    static long parseId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,19}")) {
            throw new ApiException(400, "INVALID_REQUEST", "请求格式、编号或分页参数错误");
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw ApiException.notFound();
        }
    }

    static ApiException invalidBody() {
        return new ApiException(400, "VALIDATION_FAILED", "请求正文格式错误或包含未知字段");
    }

    /** Read bridge used by module 1 when a non-author asks for an admitted frozen version. */
    @Service
    public static class CommunityCaseReader implements com.aiscam.antiscam.volunteer.submission.CommunityCaseReadPort {
        private final CommunityRepository community;
        private final com.aiscam.antiscam.volunteer.MembershipRepository memberships;

        public CommunityCaseReader(CommunityRepository community,
                                   com.aiscam.antiscam.volunteer.MembershipRepository memberships) {
            this.community = community;
            this.memberships = memberships;
        }

        @Override
        public SubmissionService.Detail read(long viewerId, long topicId, String versionId) {
            if (memberships.current(viewerId).filter(m -> "ACTIVE".equals(m.getStatus())).isEmpty()) {
                throw new ApiException(403, "FORBIDDEN", "需要有效的志愿者资格");
            }
            long requested;
            try {
                requested = versionId == null ? 0 : parseId(versionId);
            } catch (ApiException ex) {
                return null;
            }
            var admitted = community.admittedByTopic(topicId).orElse(null);
            if (admitted == null || requested != 0 && requested != admitted.sourceVersionId()) {
                return null;
            }
            var sources = admitted.sources().stream()
                    .map(source -> new SubmissionService.Evidence(source.id(), source.type(), source.quote()))
                    .toList();
            return new SubmissionService.Detail(Long.toString(admitted.topicId()),
                    Long.toString(admitted.sourceVersionId()), admitted.category(), admitted.text(), "PASS",
                    admitted.stars(), List.of(), List.of(), "COMMUNITY", sources, null, null, null);
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder out = new StringBuilder();
            for (byte value : digest) out.append(String.format("%02x", value));
            return out.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String canonical(ObjectMapper mapper, Object value) {
        try {
            return sha256Hex(mapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
