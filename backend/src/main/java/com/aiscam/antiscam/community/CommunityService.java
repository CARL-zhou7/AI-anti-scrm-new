package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.chat.ChatAudio;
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
import java.util.HexFormat;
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
                                    String sourceCommentId, String requestKey, String branchId, String baseRevisionId,
                                    String intent, String title, String category, String selection, String editedText,
                                    String reason, String revisesId, String sourceRevisionId, List<String> jointIds,
                                    List<ProposalSource> sources) {}
    public record ProposalSource(String type, String quote, String url, String locator) {}

    private static final String MERGE_KIND = "COMMUNITY_MERGE";
    private static final String COMMENT_SCOPE = "COMMUNITY_COMMENTS|createdAtDesc,idDesc";
    private static final String CONTRIBUTION_SCOPE = "COMMUNITY_CONTRIBUTIONS|createdAtDesc,idDesc";
    private static final String CASE_SCOPE = "COMMUNITY|admittedAtDesc,idDesc";

    private final SubmissionAccess access;
    private final CommunityRepository community;
    private final ReviewRepository reviews;
    private final ObjectMapper mapper;
    private final SignedCursor cursors = new SignedCursor();
    private final CommunityConfig.ReviewClock clock;
    private final CommunityWorkflowRepository workflow;

    public CommunityService(SubmissionAccess access, CommunityRepository community, ReviewRepository reviews,
                            ObjectMapper mapper, CommunityConfig.ReviewClock clock, CommunityWorkflowRepository workflow) {
        this.access = access;
        this.community = community;
        this.reviews = reviews;
        this.mapper = mapper;
        this.clock = clock;
        this.workflow = workflow;
    }

    @Transactional(readOnly = true)
    public CommunityViews.CasePage list(Account account, String category, String cursor, int limit) {
        return list(account, category, null, "ALL", cursor, limit);
    }

    @Transactional(readOnly = true)
    public CommunityViews.CasePage list(Account account, String category, String search, String filter, String cursor, int limit) {
        long viewer = access.account(account, false, true);
        search = searchTerm(search);
        if (limit < 1 || limit > 100 || category != null && !validCategory(category)
                || !Set.of("ALL","LATEST","NEEDS_WORK","TO_VOTE","PARTICIPATED").contains(filter)) {
            throw new ApiException(400, "INVALID_REQUEST", "请检查分类和分页参数");
        }
        String scope = CASE_SCOPE + "|" + (category == null ? "" : category) + "|" + filter + "|" + search;
        Instant before = null;
        long beforeId = 0;
        if (cursor != null) {
            String[] key = cursors.decode(scope, account.id(), cursor)
                    .orElseThrow(ApiException::invalidCursor).split(":");
            before = Instant.ofEpochMilli(Long.parseLong(key[0]));
            beforeId = Long.parseLong(key[1]);
        }
        var rows = community.feed(category, search, filter, viewer, before, beforeId, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            next = cursors.encode(scope, account.id(), last.admittedAt().toEpochMilli() + ":" + last.id());
        }
        return new CommunityViews.CasePage(rows.stream().limit(limit).map(this::view).toList(), next);
    }

    @Transactional(readOnly = true)
    public List<String> caseTypes(Account account) {
        access.account(account, false, true);
        return community.visibleCaseTypes();
    }

    static String searchTerm(String search) {
        if (search == null) return "";
        String term = search.strip();
        if (term.length() > 120) throw new ApiException(400, "INVALID_REQUEST", "关键词最多120个字符");
        return term;
    }

    @Transactional(readOnly = true)
    public CommunityViews.CaseDetailView detail(Account account, String id, String versionId) {
        return detail(account, id, versionId, null);
    }

    @Transactional(readOnly = true)
    public CommunityViews.CaseDetailView detail(Account account, String id, String versionId, String branchId) {
        long userId = access.account(account, false, true);
        long topicId = parseId(id);
        var admitted = community.admittedByTopic(topicId).orElseThrow(ApiException::notFound);
        if (versionId != null && parseId(versionId) != admitted.sourceVersionId()) throw ApiException.notFound();
        var branch = branchId == null ? workflow.main(topicId) : workflow.branch(parseId(branchId));
        if (branchId != null && (branch == null || !id.equals(branch.topicId()))) throw ApiException.notFound();
        return detailView(admitted, userId, branch);
    }

    @Transactional(readOnly = true)
    public CommunityViews.CommentPage comments(Account account, String id, String cursor, int limit) {
        return comments(account, id, cursor, limit, null);
    }

    @Transactional(readOnly = true)
    public CommunityViews.CommentPage comments(Account account, String id, String cursor, int limit, Long proposal) {
        access.account(account, false, true);
        long topicId = parseId(id);
        requireAdmitted(topicId);
        if (limit < 1 || limit > 100) throw new ApiException(400, "INVALID_REQUEST", "分页大小必须在 1 到 100 之间");
        String scope = COMMENT_SCOPE + "|" + topicId + (proposal == null ? "" : "|" + proposal);
        Instant after = null;
        long afterId = 0;
        if (cursor != null && !cursor.isBlank()) {
            String[] key = cursors.decode(scope, account.id(), cursor)
                    .orElseThrow(ApiException::invalidCursor).split(":");
            after = Instant.ofEpochMilli(Long.parseLong(key[0]));
            afterId = Long.parseLong(key[1]);
        }
        var rows = proposal == null ? community.comments(topicId, after, afterId, limit + 1)
                : community.comments(topicId, after, afterId, limit + 1, proposal);
        String next = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            next = cursors.encode(scope, account.id(), last.createdAt().toEpochMilli() + ":" + last.id());
        }
        return new CommunityViews.CommentPage(rows.stream().limit(limit)
                .map(this::commentView).toList(), next);
    }

    private CommunityViews.CommentView commentView(CommunityRepository.CommentRow row) {
        return new CommunityViews.CommentView(Long.toString(row.id()), Long.toString(row.authorId()),
                row.authorUsername(), commentText(row), row.createdAt(), row.visible() ? row.durationMs() : null);
    }

    /**
     * Comments are checked again on read: rows written before the redaction policy, or ones an operator hid, can
     * never render their original text. Unsafe material degrades to a placeholder instead.
     */
    private String commentText(CommunityRepository.CommentRow row) {
        if (!row.visible()) {
            return CommunityRedactor.PENDING_DISPLAY;
        }
        if (row.durationMs() != null) return "";
        return CommunityRedactor.display(row.body());
    }

    @Transactional
    public CommunityViews.CommentView addComment(Account account, String id, JsonNode body) {
        return addComment(account, id, body, null);
    }

    @Transactional
    public CommunityViews.CommentView addComment(Account account, String id, JsonNode body, Long proposal) {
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
            long commentId = community.insertComment(topicId, userId, "", "PENDING", now, proposal);
            community.insertAudit(userId, "USER", "COMMUNITY_COMMENT_PENDING", "community_comment:" + commentId,
                    "NONE", "PENDING", sanitized.reason(), requestId(commentId), now);
            return new CommunityViews.CommentView(Long.toString(commentId), Long.toString(userId),
                    account.username(), CommunityRedactor.PENDING_DISPLAY, now, null);
        }
        long commentId = community.insertComment(topicId, userId, sanitized.text(), "VISIBLE", now, proposal);
        community.insertAudit(userId, "USER", "COMMUNITY_COMMENT", "community_comment:" + commentId,
                "NONE", "CREATED", "同案评论", requestId(commentId), now);
        return new CommunityViews.CommentView(Long.toString(commentId), Long.toString(userId),
                account.username(), sanitized.text(), now, null);
    }

    @Transactional(readOnly = true)
    public void checkDiscussionAccess(Account account, String id) {
        access.account(account, false, true);
        requireAdmitted(parseId(id));
    }

    @Transactional
    public CommunityViews.CommentView addVoiceComment(Account account, String id, String requestKey, ChatAudio.Decoded voice) {
        long userId = access.account(account, true, true);
        long topicId = parseId(id);
        requireAdmitted(topicId);
        if (!requestKey.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new ApiException(422, "VALIDATION_FAILED", "requestKey 必须是标准 UUID");
        }
        String actor = "USER:" + userId;
        String operation = "POST /cases/" + topicId + "/comments/voice";
        byte[] hash = HexFormat.of().parseHex(voice.inputDigest());
        var receipt = community.receipt(actor, operation, requestKey);
        if (receipt.isPresent()) {
            if (!MessageDigest.isEqual(hash, receipt.get().hash())) {
                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "该请求编号已用于其他录音");
            }
            return community.comment(parseId(receipt.get().resultRef().substring("community_comment:".length())))
                    .filter(CommunityRepository.CommentRow::visible).map(this::commentView).orElseThrow(ApiException::notFound);
        }
        Instant now = clock.now();
        long commentId = community.insertComment(topicId, userId, "", "VISIBLE", now);
        community.saveCommentVoice(commentId, voice.durationMs(), voice.wav());
        String ref = "community_comment:" + commentId;
        community.insertReceipt(actor, operation, requestKey, hash, ref, now);
        community.insertAudit(userId, "USER", "COMMUNITY_COMMENT", ref, "NONE", "CREATED", "同案语音评论", requestKey, now);
        return new CommunityViews.CommentView(Long.toString(commentId), Long.toString(userId),
                account.username(), "", now, voice.durationMs());
    }

    @Transactional(readOnly = true)
    public byte[] commentVoice(Account account, String id, String commentId) {
        checkDiscussionAccess(account, id);
        return community.commentVoice(parseId(id), parseId(commentId)).orElseThrow(ApiException::notFound);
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

    @Transactional(readOnly = true)
    public CommunityViews.ContributionPage contributions(Account account, String id, String cursor, int limit) {
        long viewerId = access.account(account, false, true);
        long topicId = parseId(id);
        requireAdmitted(topicId);
        if (limit < 1 || limit > 100) throw new ApiException(400, "INVALID_REQUEST", "分页大小必须在 1 到 100 之间");
        String scope = CONTRIBUTION_SCOPE + "|" + topicId;
        Instant before = null;
        long beforeId = 0;
        if (cursor != null && !cursor.isBlank()) {
            String[] key = cursors.decode(scope, account.id(), cursor)
                    .orElseThrow(ApiException::invalidCursor).split(":");
            before = Instant.ofEpochMilli(Long.parseLong(key[0]));
            beforeId = Long.parseLong(key[1]);
        }
        var rows = community.contributions(topicId, before, beforeId, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            next = cursors.encode(scope, account.id(), last.createdAt().toEpochMilli() + ":" + last.id());
        }
        return new CommunityViews.ContributionPage(rows.stream().limit(limit)
                .map(row -> contributionDetail(topicId, row, viewerId)).toList(), next);
    }

    @Transactional(readOnly = true)
    public CommunityViews.ContributionDetailView contribution(Account account, String id) {
        long viewer = access.account(account, false, true);
        long contribution = parseId(id);
        var row = community.contribution(contribution).orElseThrow(ApiException::notFound);
        requireAdmitted(row.topicId());
        if (row.authorId() != viewer && !"SUCCEEDED".equals(row.status())) throw ApiException.notFound();
        return contributionDetail(row.topicId(), community.contributionDetails(contribution), viewer);
    }

    private CommunityViews.ContributionDetailView contributionDetail(long topic, CommunityRepository.ContributionHistoryRow row, long viewer) {
        boolean visible = row.authorId() == viewer || "SUCCEEDED".equals(row.status());
        var proposal = visible ? workflow.proposal(row.id()) : null;
        var data = proposal == null ? null : proposal.data();
        return new CommunityViews.ContributionDetailView(Long.toString(row.id()), Long.toString(row.authorId()),
                Long.toString(row.versionId()), visible ? CommunityRedactor.display(row.body())
                        : "该建议正在审核或等待复核，正文暂不对其他成员展示。", row.status(), row.jobStatus(),
                visible ? row.errorCode() : null, proposal == null ? row.reviewIds() : workflow.reviewIds(row.id()),
                row.createdAt(), visible ? community.processingNote(row.id()) : null, Long.toString(topic),
                proposal == null ? null : Long.toString(proposal.branchId()),
                proposal == null || proposal.baseRevisionId() == null ? null : proposal.baseRevisionId().toString(),
                proposal == null || proposal.draftBranchId() == null ? null : proposal.draftBranchId().toString(),
                data == null ? null : data.title(), data == null ? null : data.category(), data == null ? null : data.reason(),
                data == null ? null : data.editedText(), data == null ? null : data.revisesId(),
                data == null ? null : data.sourceRevisionId(), data == null ? null : data.jointIds(),
                data == null ? null : data.sources(), data == null ? null : data.intent(),
                proposal == null ? null : workflow.relatedIds(row.id()));
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public CommunityViews.ContributionView contribute(Account account, String id, JsonNode body) {
        long userId = access.account(account, true, true);
        long topicId = parseId(id);
        community.lockTopic(topicId);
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
        if (sourceCommentId != null) {
            var previous = community.contributionByComment(sourceCommentId);
            if (previous.isPresent()) return contributionView(previous.get());
        }
        Instant now = clock.now();
        var proposal = proposal(admitted, userId, input, sanitized);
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
        if (proposal != null) {
            workflow.saveProposal(contributionId, proposal.branchId(), proposal.baseRevisionId(), proposal.draftBranchId(), proposal.data());
        }
        long jobId = community.insertJob(MERGE_KIND, "contribution:" + contributionId,
                "contribution:" + contributionId, now);
        community.updateContribution(contributionId, "QUEUED", null, jobId, now);
        community.insertReceipt(actor, operation, input.requestKey(), hash, "contribution:" + contributionId, now);
        community.insertAudit(userId, "USER", "COMMUNITY_CONTRIBUTION", "community_contribution:" + contributionId,
                "NONE", "QUEUED", sourceCommentId == null ? "主动补充" : "转交本人同案评论", input.requestKey(), now);
        return new CommunityViews.ContributionView(Long.toString(contributionId), Long.toString(jobId), "QUEUED");
    }

    private CommunityWorkflowRepository.Proposal proposal(CommunityRepository.AdmittedCase admitted, long user,
            ContributionInput input, CommunityRedactor.Sanitized body) {
        String intent = input.intent() == null ? "AMEND" : input.intent();
        if (!Set.of("AMEND", "FORK", "QUESTION").contains(intent)) throw invalidBody();
        long topic = admitted.topicId();
        var branch = input.branchId() == null ? workflow.main(topic) : workflow.branch(parseId(input.branchId()));
        if (branch == null || !branch.topicId().equals(Long.toString(topic))) throw ApiException.notFound();
        if ("AMEND".equals(intent) && branch.headRevisionId() == null && branch.parentRevisionId() == null
                && admitted.authorId() == user && workflow.initialRejected(parseId(branch.branchId()))) {
            intent = "INITIAL";
        }
        String base = input.baseRevisionId() == null ? branch.headRevisionId() : input.baseRevisionId();
        if (input.baseRevisionId() != null && input.branchId() == null) throw invalidBody();
        var revision = base == null ? null : workflow.revision(parseId(base));
        if (base != null && (revision == null || !revision.branchId().equals(branch.branchId()))) throw ApiException.notFound();
        if ("SUSPENDED".equals(branch.status()) || ("FORK".equals(intent) && revision == null)) {
            throw new ApiException(409, "STATE_CONFLICT", "请从已确认的版本发起提议");
        }
        if ("AMEND".equals(intent) && input.branchId() != null && input.baseRevisionId() == null && revision != null) {
            throw new ApiException(409, "VERSION_CONFLICT", "基础版本已变化，请刷新后重试");
        }
        if (!body.safe()) return null;
        String targetText = revision == null ? admitted.text() : revision.text();
        String selection = safeField(input.selection(), 16000);
        if (selection != null && !targetText.contains(selection)) {
            throw new ApiException(422, "VALIDATION_FAILED", "选段不在基础版本中");
        }
        if (input.sourceRevisionId() != null) {
            var source = workflow.revision(parseId(input.sourceRevisionId()));
            if (source == null || !source.topicId().equals(branch.topicId())) throw ApiException.notFound();
        }
        Long draft = null;
        if (input.revisesId() != null) {
            long old = parseId(input.revisesId());
            community.contribution(old).filter(c -> c.topicId() == topic && c.authorId() == user)
                    .orElseThrow(ApiException::notFound);
            var prior = workflow.proposal(old);
            if ("FORK".equals(intent)) {
                if (prior == null || prior.draftBranchId() == null
                        || !java.util.Objects.equals(prior.baseRevisionId(), parseId(base))
                        || prior.branchId() != parseId(branch.branchId())
                        || !"DRAFT".equals(workflow.branch(prior.draftBranchId()).status())) {
                    throw new ApiException(409, "STATE_CONFLICT", "该分支草稿已经变化，请刷新后重试");
                }
                draft = prior.draftBranchId();
            }
        }
        List<String> joint = input.jointIds() == null ? List.of() : input.jointIds();
        if (joint.size() > 20 || joint.size() == 1 || new HashSet<>(joint).size() != joint.size()) throw invalidBody();
        for (String id : joint) {
            community.contribution(parseId(id)).filter(c -> c.topicId() == topic && "SUCCEEDED".equals(c.status()))
                    .orElseThrow(ApiException::notFound);
        }
        List<CommunityViews.Source> sources = new ArrayList<>();
        if (input.sources() != null) {
            if (input.sources().size() > 10) throw invalidBody();
            for (ProposalSource source : input.sources()) {
                if (source == null || !Set.of("LINK", "DOCUMENT", "TESTIMONY", "TEACHING").contains(source.type())) {
                    throw invalidBody();
                }
                String quote = safeField(source.quote(), 2000);
                String locator = source.url() == null ? source.locator() : source.url();
                String url = "LINK".equals(source.type()) ? CommunityRedactor.publicUrl(locator) : null;
                if ("LINK".equals(source.type()) && url == null || quote == null) throw invalidBody();
                sources.add(new CommunityViews.Source("volunteer-" + (sources.size() + 1), source.type(), quote, url));
            }
        }
        String title = safeField(input.title(), 120);
        if (title == null) title = body.text().lines().findFirst().orElse("共创提议").codePoints().limit(48)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        var data = new CommunityWorkflowRepository.ProposalData(intent, title, safeField(input.category(), 32),
                selection, safeField(input.editedText(), 16000), safeField(input.reason(), 2000),
                input.revisesId(), input.sourceRevisionId(), joint, List.copyOf(sources), null);
        return new CommunityWorkflowRepository.Proposal(parseId(branch.branchId()), base == null ? null : parseId(base), draft, data);
    }

    private static String safeField(String value, int limit) {
        if (value == null || value.isBlank()) return null;
        var safe = CommunityRedactor.sanitize(value);
        if (!safe.safe() || safe.text().codePointCount(0, safe.text().length()) > limit) {
            throw new ApiException(422, "VALIDATION_FAILED", "请检查内容长度并移除个人隐私信息");
        }
        return safe.text();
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
                admitted.unsourced(), community.publicationView(admitted.sourceVersionId()),
                community.cardStats(admitted.topicId(), admitted.sourceVersionId()));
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

    private CommunityViews.CaseDetailView detailView(CommunityRepository.AdmittedCase admitted, long userId,
            CommunityWorkflowRepository.Branch branch) {
        var revision = branch == null || branch.headRevisionId() == null ? null : workflow.revision(parseId(branch.headRevisionId()));
        return new CommunityViews.CaseDetailView(Long.toString(admitted.topicId()),
                Long.toString(admitted.sourceVersionId()), admitted.category(), admitted.text(), "PASS",
                admitted.stars(), List.of(), List.of(), "COMMUNITY", safeSources(admitted.sources()),
                admitted.unsourced(),
                community.likeCount(admitted.topicId()), community.commentCount(admitted.topicId()),
                community.liked(admitted.topicId(), userId), community.publicationView(admitted.sourceVersionId()),
                community.cardStats(admitted.topicId(), admitted.sourceVersionId()), branch, revision);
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
