package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Appeals are review requests, never publication changes: they only open an issue for a processed decision. */
@Service
public class AppealService {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Issue(String issueId, String kind, String targetId, String reason, String status, int version,
                        String assigneeId, String resolution, List<String> evidenceIds, Boolean ownerGrantRequired) {}

    private final SubmissionAccess access;
    private final SubmissionRepository cases;
    private final CaseReviewService reviews;
    private final CaseReviewRepository issues;

    AppealService(SubmissionAccess access, SubmissionRepository cases, CaseReviewService reviews,
                  CaseReviewRepository issues) {
        this.access = access;
        this.cases = cases;
        this.reviews = reviews;
        this.issues = issues;
    }

    @Transactional
    public Issue submit(Account account, String id, JsonNode body) {
        // An appeal is not a new submission: a suspended volunteer may still contest an earlier decision.
        long owner = access.account(account, true, false);
        if (body == null || !body.isObject()) throw invalid();
        var allowed = Set.of("versionId", "reason", "requestKey");
        if (!body.properties().stream().map(java.util.Map.Entry::getKey).allMatch(allowed::contains)) throw invalid();
        String version = text(body, "versionId");
        if (!version.matches("[1-9][0-9]{0,19}")) throw invalid();
        String reason = text(body, "reason");
        if (reason.codePointCount(0, reason.length()) > 16000) throw invalid();
        String key = text(body, "requestKey").toLowerCase(Locale.ROOT);
        if (!key.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid();
        long versionId = Long.parseLong(version);

        var topic = cases.owned(owner, SubmissionService.parseId(id));
        var revision = cases.version(owner, topic.id, versionId);
        var review = reviews.review(revision.id);
        boolean decided = "RETURNED".equals(topic.status)
                || review.verdict() == ContentVerdict.REJECT || review.verdict() == ContentVerdict.HOLD;
        if (!decided) {
            throw new ApiException(409, "APPEAL_NOT_AVAILABLE", "当前投稿尚无可申诉的审核决定");
        }
        String actor = "USER:" + owner;
        String operation = "POST /cases/" + id + "/appeals";
        byte[] hash = hash(versionId, reason, key);
        var receipt = cases.receipt(actor, operation, key);
        if (receipt.isPresent()) {
            if (!MessageDigest.isEqual(hash, receipt.get().hash())) {
                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "该请求编号已用于其他申诉");
            }
            return issues.appeal(receipt.get().versionId(), owner).map(this::issue)
                    .orElseThrow(ApiException::notFound);
        }
        if (issues.openAppeal(owner, versionId).isPresent()) {
            throw new ApiException(409, "APPEAL_EXISTS", "该修订已有处理中的申诉");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        long issueId = issues.createAppeal(owner, topic.id, versionId, reason, now);
        // The same receipt table serializes repeated appeal submissions for this owner and case.
        var fresh = issues.appeal(issueId, owner).orElseThrow(ApiException::notFound);
        cases.recordReceipt(actor, operation, key, hash, Long.toString(issueId), now);
        return issue(fresh);
    }

    private Issue issue(CaseReviewRepository.AppealRow row) {
        return new Issue(Long.toString(row.id()), row.kind(), Long.toString(row.topicId()), row.reason(),
                row.status(), row.rowVersion(), row.assigneeId(), row.resolution(), List.of(), false);
    }

    private static byte[] hash(long versionId, String reason, String key) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest((versionId + "\n" + reason + "\n" + key).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String text(JsonNode body, String field) {
        String value = body.path(field).textValue();
        if (value == null || value.isBlank()) throw invalid();
        return value.strip();
    }

    private static ApiException invalid() {
        return new ApiException(422, "VALIDATION_FAILED", "请检查申诉的版本、理由和请求编号");
    }
}
