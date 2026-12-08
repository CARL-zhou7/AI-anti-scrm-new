package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.SubmissionService.Evidence;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminCaseService {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AdminCase(String topicId, String versionId, String category, String text, String reviewVerdict,
                            Integer stars, List<String> missing, List<String> questions, String visibility,
                            List<Evidence> sources) {}

    private final SubmissionRepository cases;
    private final CaseReviewService reviews;

    AdminCaseService(SubmissionRepository cases, CaseReviewService reviews) {
        this.cases = cases;
        this.reviews = reviews;
    }

    @Transactional(readOnly = true)
    public AdminCase detail(Account account, String id, String versionId) {
        if (account == null || account.role() != UserRole.ADMIN) {
            throw new ApiException(403, "FORBIDDEN", "需要管理员权限");
        }
        long topicId = SubmissionService.parseId(id);
        var topic = cases.topic(topicId);
        if (topic.currentDraftId == null) throw ApiException.notFound();
        long target = versionId == null ? topic.currentDraftId : SubmissionService.parseId(versionId);
        var version = cases.versionInTopic(topicId, target);
        var review = reviews.review(version.id);
        var sources = cases.evidence(version).stream()
                .map(e -> new Evidence(e.id.toString(), e.sourceType, AdminRedactor.text(e.privateQuote))).toList();
        // Historical revisions stay private even when the current draft has progressed.
        String visibility = target == topic.currentDraftId ? topic.status : "PRIVATE";
        return new AdminCase(Long.toString(topic.id), version.id.toString(), AdminRedactor.text(topic.category),
                AdminRedactor.text(version.privateText), review.verdict().name(), review.stars(),
                AdminRedactor.texts(review.missing()), AdminRedactor.texts(review.questions()), visibility, sources);
    }
}
