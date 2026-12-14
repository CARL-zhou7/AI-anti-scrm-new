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
                           List<Source> sources, boolean unsourced) {}

    /** Community detail adds the case-home counters that the list payload does not need. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CaseDetailView(String topicId, String versionId, String category, String text, String reviewVerdict,
                                 Integer stars, List<String> missing, List<String> questions, String visibility,
                                 List<Source> sources, boolean unsourced, int likeCount, int commentCount,
                                 boolean liked) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CasePage(List<CaseView> items, String nextCursor) {}

    public record CommentView(String commentId, String authorId, String text, Instant createdAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CommentPage(List<CommentView> items, String nextCursor) {}

    public record LikeView(boolean active, int count) {}

    public record ContributionView(String contributionId, String jobId, String status) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DiffView(String field, String before, String after) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReviewView(String reviewId, String versionId, String frozenHash, String kind, String scope,
                             String status, List<Source> evidence, List<DiffView> diff, String effect,
                             Instant openedAt, Instant eligibleAt, int minVoters, int minPercent,
                             int forCount, int againstCount, String myVote, List<String> applicableModes,
                             boolean unsourced) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReviewPage(List<ReviewView> items, String nextCursor) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PendingContributionView(String contributionId, String topicId, String versionId, String authorId,
                                          String status, String errorCode, Instant updatedAt) {}

    /**
     * Weighted rolling-7-day ranking row. {@code score} is the normalized weighted sum on a 100-point scale
     * (45% independent valid voters, 25% visible comments, 30% adopted supplements/corrections; each metric divided
     * by its board-wide maximum, weighted, then multiplied by 100); likes are display-only.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RankView(String topicId, int rank, String category, String score, int participantCount7d,
                           int commentCount7d, int adoptedSupplementCount7d, int likeCount7d,
                           Instant lastDiscussionAt, Instant asOf) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RankPage(List<RankView> items, String nextCursor, Instant asOf) {}
}
