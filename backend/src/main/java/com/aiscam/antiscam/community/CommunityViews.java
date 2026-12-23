package com.aiscam.antiscam.community;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/** Public module-2 payloads; field names follow docs/V4/04-接口文档.md. */
public final class CommunityViews {
    private CommunityViews() {}

    /** A redacted source; {@code url} is only filled for a public news link, never for arbitrary text. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Source(String id, String type, String quote, String url) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CaseView(String topicId, String versionId, String category, String text, String reviewVerdict,
                           Integer stars, List<String> missing, List<String> questions, String visibility,
                           List<Source> sources, boolean unsourced, PublicationView published, CardStats stats) {}

    public record CardStats(String title, int participantCount, int commentCount, int proposalCount,
                            int branchCount, int adaptationCount, Instant updatedAt) {}
    public record AdminEntry(String id, String topicId, String title, String status, String detail, Instant at,
                             String caseTitle) {}

    /** Community detail adds the case-home counters that the list payload does not need. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CaseDetailView(String topicId, String versionId, String category, String text, String reviewVerdict,
                                 Integer stars, List<String> missing, List<String> questions, String visibility,
                                 List<Source> sources, boolean unsourced, int likeCount, int commentCount,
                                 boolean liked, PublicationView published, CardStats stats,
                                 CommunityWorkflowRepository.Branch branch, CommunityWorkflowRepository.Revision revision) {}

    public record PublicationView(String reviewId, String text, Instant publishedAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CasePage(List<CaseView> items, String nextCursor) {}

    public record CommentView(String commentId, String authorId, String authorUsername, String text,
                              Instant createdAt, Integer durationMs) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CommentPage(List<CommentView> items, String nextCursor) {}

    public record LikeView(boolean active, int count) {}

    public record ContributionView(String contributionId, String jobId, String status) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ContributionDetailView(String contributionId, String authorId, String versionId, String text,
                                         String status, String jobStatus, String errorCode, List<String> reviewIds,
                                         Instant createdAt, String processingNote, String topicId, String branchId,
                                         String baseRevisionId, String draftBranchId, String title, String category,
                                         String reason, String editedText, String revisesId, String sourceRevisionId,
                                         List<String> jointIds, List<Source> sources, String intent, List<String> relatedIds) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ContributionPage(List<ContributionDetailView> items, String nextCursor) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DiffView(String field, String before, String after) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReviewView(String reviewId, String versionId, String frozenHash, String kind, String scope,
                             String status, List<Source> evidence, List<DiffView> diff, String effect,
                             Instant openedAt, Instant eligibleAt, int minVoters, int minPercent,
                             int forCount, int againstCount, String myVote, List<String> applicableModes,
                             boolean unsourced, String candidateText, ContributionMergeModel.Assessment assessment,
                             String publicationStatus, String action, String branchId, String baseRevisionId,
                             String draftBranchId, String applicationStatus, String resultRevisionId,
                             List<String> contributionIds, String topicId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReviewPage(List<ReviewView> items, String nextCursor) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PendingContributionView(String contributionId, String topicId, String versionId, String authorId,
                                          String authorName, String category, String caseTitle, String caseText,
                                          String text, List<Source> sources, String sourceCommentId, String status,
                                          String errorCode, boolean retryable, Instant createdAt, Instant updatedAt,
                                          String processingNote) {}

    /**
     * Weighted rolling-7-day ranking row. {@code score} is the normalized weighted sum on a 100-point scale
     * (45% independent valid voters, 25% visible comments, 30% adopted supplements/corrections; each metric divided
     * by its board-wide maximum, weighted, then multiplied by 100); likes are display-only.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RankView(String topicId, int rank, String category, String score, int participantCount7d,
                           int commentCount7d, int adoptedSupplementCount7d, int likeCount7d,
                           Instant lastDiscussionAt, Instant asOf, String title) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RankPage(List<RankView> items, String nextCursor, Instant asOf) {}
}
