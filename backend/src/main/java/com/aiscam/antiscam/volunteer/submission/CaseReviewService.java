package com.aiscam.antiscam.volunteer.submission;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Applies check results only to the current draft and never publishes a community case by itself. */
@Service
public class CaseReviewService {
    record Review(ContentVerdict verdict, Integer stars, List<String> missing, List<String> questions) {}

    private final EntityManager em;
    private final CaseReviewRepository reviews;
    private final DomainJobRepository jobs;
    private final SubmissionRepository cases;

    CaseReviewService(EntityManager em, CaseReviewRepository reviews, DomainJobRepository jobs,
                      SubmissionRepository cases) {
        this.em = em;
        this.reviews = reviews;
        this.jobs = jobs;
        this.cases = cases;
    }

    @Transactional(readOnly = true)
    Review review(long versionId) {
        var content = reviews.latest(versionId, "CONTENT");
        var completeness = reviews.latest(versionId, "COMPLETENESS");
        List<String> missing = completeness.map(CaseReviewRepository.CheckRow::missing).orElse(List.of());
        List<String> questions = completeness.map(CaseReviewRepository.CheckRow::questions).orElse(List.of());
        return new Review(content.map(row -> ContentVerdict.valueOf(row.verdict())).orElse(ContentVerdict.PENDING),
                completeness.map(CaseReviewRepository.CheckRow::stars).orElse(null), missing, questions);
    }

    @Transactional(readOnly = true)
    String completenessStatus(long versionId) {
        return reviews.completenessStatus(versionId);
    }

    /** Raw domain-job status for one check of one version; lets the detail page distinguish waiting from failure. */
    @Transactional(readOnly = true)
    String jobStatus(long versionId, String kind) {
        return reviews.jobStatus(versionId, kind).orElse(null);
    }

    @Transactional
    boolean completeContent(DomainJobRepository.Claim claim, CaseCheckModel.Content result) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (!jobs.succeeded(claim, now)) return false;
        Long versionId = ref(claim.payloadRef());
        if (versionId == null) return true;
        CaseVersion version = em.find(CaseVersion.class, versionId);
        if (version == null) return true;
        CaseTopic topic = em.find(CaseTopic.class, version.topicId, LockModeType.PESSIMISTIC_WRITE);
        if (topic == null) return true;
        boolean current = Objects.equals(topic.currentDraftId, versionId);
        if (reviews.insert(versionId, "CONTENT", claim.attempts(), result.verdict(), null, List.of(), List.of(),
                abbreviate(result.reason()), cleanRefs(result.quoteRefs()), topic.followupCount, now) == 0) {
            return true;
        }
        if (current) evaluate(topic);
        return true;
    }

    @Transactional
    boolean completeCompleteness(DomainJobRepository.Claim claim, CaseCheckModel.Completeness result) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (!jobs.succeeded(claim, now)) return false;
        Long versionId = ref(claim.payloadRef());
        if (versionId == null) return true;
        CaseVersion version = em.find(CaseVersion.class, versionId);
        if (version == null) return true;
        CaseTopic topic = em.find(CaseTopic.class, version.topicId, LockModeType.PESSIMISTIC_WRITE);
        if (topic == null) return true;
        boolean current = Objects.equals(topic.currentDraftId, versionId);
        int stars = result.stars();
        // The product caps an unsourced account at three stars, even when the model spoke more generously.
        boolean sourced = !cases.evidence(version).isEmpty();
        if (!sourced) stars = Math.min(stars, 3);
        List<String> missing = stars >= 5 ? List.of() : cleanMissing(result.missing());
        String question = stars >= 5 ? "" : cleanQuestion(result.question());
        int followupCount = topic.followupCount;
        List<String> questions = List.of();
        if (current && !question.isBlank() && followupCount < 5 && !duplicate(topic.id, question)) {
            followupCount++;
            questions = List.of(question);
        }
        if (reviews.insert(versionId, "COMPLETENESS", claim.attempts(), ContentVerdict.PASS, stars, missing,
                questions, "", List.of(), followupCount, now) == 0) {
            return true;
        }
        if (current) {
            topic.followupCount = followupCount;
            evaluate(topic);
        }
        return true;
    }

    /** After the last retry the job stays failed and the submission remains private with a PENDING snapshot. */
    @Transactional
    boolean fail(DomainJobRepository.Claim claim, String code, String reason) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (!jobs.failed(claim, now, code)) return false;
        Long versionId = ref(claim.payloadRef());
        if (versionId == null) return true;
        CaseVersion version = em.find(CaseVersion.class, versionId);
        if (version == null) return true;
        CaseTopic topic = em.find(CaseTopic.class, version.topicId);
        reviews.insert(versionId, claim.kind(), claim.attempts(), ContentVerdict.PENDING, null, List.of(), List.of(),
                abbreviate(reason), List.of(), topic == null ? 0 : topic.followupCount, now);
        return true;
    }

    /**
     * PASS with three or more stars only becomes eligible; visibility stays PRIVATE because this module deliberately
     * has no automatic community publication. A returned or held draft can never be public.
     */
    private void evaluate(CaseTopic topic) {
        var content = reviews.latest(topic.currentDraftId, "CONTENT");
        var completeness = reviews.latest(topic.currentDraftId, "COMPLETENESS");
        ContentVerdict verdict = content.map(row -> ContentVerdict.valueOf(row.verdict())).orElse(ContentVerdict.PENDING);
        Integer stars = completeness.map(CaseReviewRepository.CheckRow::stars).orElse(null);
        String status = "PRIVATE";
        if (verdict == ContentVerdict.REJECT) status = "RETURNED";
        else if (verdict == ContentVerdict.PASS && stars != null && stars < 3) status = "RETURNED";
        topic.status = status;
    }

    private boolean duplicate(long topicId, String question) {
        String normalized = normalize(question);
        return reviews.issuedQuestions(topicId).stream().map(CaseReviewService::normalize)
                .anyMatch(normalized::equals);
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[\\s，。！？、,.!?]", "");
    }

    private static Long ref(String value) {
        if (value == null || !value.matches("case_version:[1-9][0-9]{0,19}")) return null;
        try { return Long.parseLong(value.substring("case_version:".length())); }
        catch (NumberFormatException ex) { return null; }
    }

    private static String abbreviate(String value) {
        if (value == null) return "";
        return value.length() <= 4000 ? value : value.substring(0, 4000);
    }

    private static List<String> cleanRefs(List<String> refs) {
        if (refs == null) return List.of();
        return refs.stream().filter(Objects::nonNull).map(String::strip).filter(value -> !value.isBlank())
                .filter(value -> value.length() <= 200).limit(20).toList();
    }

    private static List<String> cleanMissing(List<String> missing) {
        if (missing == null) return List.of();
        return missing.stream().filter(Objects::nonNull).map(String::strip).filter(value -> !value.isBlank())
                .filter(value -> value.length() <= 300).limit(8).toList();
    }

    private static String cleanQuestion(String question) {
        if (question == null) return "";
        String value = question.replaceAll("\\s+", " ").strip();
        if (value.length() > 500) value = value.substring(0, 500).strip();
        return value;
    }
}
