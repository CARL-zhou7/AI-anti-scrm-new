package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SubmissionService {
    public record CaseWrite(String topicId, String versionId, String reviewVerdict,
                            String completenessStatus, Long reportedAmountYuan) {}
    public record Evidence(String id, String type, String quote) {}
    public record Detail(String topicId, String versionId, String category, String text, String reviewVerdict,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Integer stars, List<String> missing,
                         List<String> questions, String visibility, List<Evidence> sources, Long reportedAmountYuan,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String contentCheckStatus,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String completenessCheckStatus) {}
    public record Activity(String kind, String targetId, String title, Instant at, int contractVersion) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Page(List<Activity> items, String nextCursor) {}

    private static final String SCOPE = "SUBMISSION|updatedAtDesc,idDesc";
    private final SignedCursor cursors = new SignedCursor();
    private final SubmissionAccess access;
    private final SubmissionRepository cases;
    private final CaseReviewService reviews;
    private final VoiceTranscriptService transcripts;
    private final ObjectMapper mapper;
    private final org.springframework.beans.factory.ObjectProvider<CommunityCaseReadPort> communityReads;

    SubmissionService(SubmissionAccess access, SubmissionRepository cases, CaseReviewService reviews,
                      VoiceTranscriptService transcripts, ObjectMapper mapper,
                      org.springframework.beans.factory.ObjectProvider<CommunityCaseReadPort> communityReads) {
        this.access = access;
        this.cases = cases;
        this.reviews = reviews;
        this.transcripts = transcripts;
        this.mapper = mapper;
        this.communityReads = communityReads;
    }

    @Transactional
    public CaseWrite submit(Account account, String id, JsonNode body) {
        long owner = access.account(account, true, true);
        CaseTopic topic = id == null ? null : cases.owned(owner, parseId(id));
        var input = CaseInput.parse(body, topic != null);
        String actor = "USER:" + owner;
        String operation = topic == null ? "POST /cases" : "POST /cases/" + id + "/versions";
        byte[] hash = input.fingerprint(mapper);
        var receipt = cases.receipt(actor, operation, input.requestKey());
        if (receipt.isPresent()) {
            var previous = receipt.get();
            if (!MessageDigest.isEqual(hash, previous.hash())) {
                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "该请求编号已用于其他投稿内容");
            }
            var result = cases.version(owner, topic == null ? null : topic.id, previous.versionId());
            return written(result, reviews.completenessStatus(result.id));
        }

        // A transcript is validated before anything is stored, and only the owner's ready submission draft is usable.
        if (topic == null && input.transcriptId() != null) {
            transcripts.requireUsable(owner, input.transcriptId());
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        CaseVersion parent = null;
        if (topic == null) {
            topic = new CaseTopic(owner, input.category(), now);
        } else {
            if (!topic.currentDraftId.toString().equals(input.baseVersionId())) {
                throw new ApiException(409, "VERSION_CONFLICT", "已有新修订，请核对最新稿后再提交");
            }
            parent = cases.version(owner, topic.id, topic.currentDraftId);
            int issued = reviews.review(parent.id).questions().size();
            if (input.answers().size() > issued) {
                throw new ApiException(422, "VALIDATION_FAILED", "补充回答数量超过已发出的追问");
            }
        }
        var version = cases.append(topic, parent, input, now);
        cases.register(version, actor, operation, input.requestKey(), hash);
        return written(version, "QUEUED");
    }

    private CaseWrite written(CaseVersion version, String status) {
        var review = reviews.review(version.id);
        return new CaseWrite(Long.toString(version.topicId), version.id.toString(), review.verdict().name(), status,
                version.reportedAmountYuan);
    }

    @Transactional(readOnly = true)
    public Detail detail(Account account, String id, String versionId) {
        long owner = access.account(account, false, false);
        long topicId = parseId(id);
        CaseTopic topic;
        try {
            topic = cases.owned(owner, topicId);
        } catch (ApiException ex) {
            if (ex.status != 404) throw ex;
            // Non-authors keep getting 404 for their own private drafts; only the frozen admitted version of
            // an adopted case is readable by an eligible volunteer (contract identity CASE_READER).
            CommunityCaseReadPort community = communityReads.getIfAvailable();
            Detail shared = community == null ? null : community.read(owner, topicId, versionId);
            if (shared == null) throw ex;
            return shared;
        }
        long target = versionId == null ? topic.currentDraftId : parseId(versionId);
        var version = cases.version(owner, topic.id, target);
        var review = reviews.review(version.id);
        var sources = cases.evidence(version).stream()
                .map(e -> new Evidence(e.id.toString(), e.sourceType, e.privateQuote)).toList();
        // Historical revisions are always private; only the current draft can carry a returned or eligible state.
        String visibility = target == topic.currentDraftId ? topic.status : "PRIVATE";
        return new Detail(id, version.id.toString(), scenarioTitle(topic.category), version.privateText,
                review.verdict().name(),
                review.stars(), review.missing(), review.questions(), visibility, sources, version.reportedAmountYuan,
                reviews.jobStatus(version.id, "CONTENT"),
                reviews.jobStatus(version.id, "COMPLETENESS"));
    }

    @Transactional(readOnly = true)
    public Page list(Account account, String kind, String cursor, int limit) {
        long owner = access.account(account, false, false);
        if (!"SUBMISSION".equals(kind) || limit < 1 || limit > 100) throw invalidRequest();
        Instant before = null;
        long id = 0;
        if (cursor != null) {
            var key = cursors.decode(SCOPE, account.id(), cursor).orElseThrow(ApiException::invalidCursor).split(":");
            before = Instant.ofEpochMilli(Long.parseLong(key[0]));
            id = Long.parseLong(key[1]);
        }
        var rows = cases.list(owner, before, id, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            next = cursors.encode(SCOPE, account.id(), last.updatedAt.toEpochMilli() + ":" + last.id);
        }
        return new Page(rows.stream().limit(limit).map(topic -> new Activity("SUBMISSION", topic.id.toString(),
                scenarioTitle(topic.category), topic.updatedAt, 4)).toList(), next);
    }

    /** Activity titles use the fraud-scenario name, never an internal id, date or truncated body. */
    static String scenarioTitle(String category) {
        if (category == null || category.isBlank()) return "未命名诈骗场景";
        return switch (category.strip()) {
            case "TASK_REBATE" -> "刷单返利诈骗";
            case "FAKE_INVESTMENT" -> "虚假投资理财诈骗";
            case "IMPERSONATION_LOAN" -> "冒充亲友借款诈骗";
            default -> category.strip();
        };
    }

    static long parseId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,19}")) throw invalidRequest();
        try { return Long.parseLong(value); }
        catch (NumberFormatException ex) { throw ApiException.notFound(); }
    }

    static ApiException invalidRequest() {
        return new ApiException(400, "INVALID_REQUEST", "请求格式、编号或分页参数错误");
    }
}
