package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import com.aiscam.antiscam.volunteer.submission.SubmissionAccess;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Weighted rolling-7-day community ranking.
 *
 * <p>Only adopted cases are ranked. Each metric is divided by the board-wide maximum of the same metric inside the
 * anchored 7-day window and then weighted: independent valid voters 45%, visible comments 25%, adopted and still
 * effective supplements/corrections 30%. The weighted sum is shown on a 100-point scale. Maxima are computed once for
 * the anchored window and kept in the signed cursor, so filtering and paging never recompute them. Likes are displayed
 * but never scored. Ties break by case id.</p>
 */
@Service
public class RankingService {
    static final BigDecimal VOTER_WEIGHT = new BigDecimal("0.45");
    static final BigDecimal COMMENT_WEIGHT = new BigDecimal("0.25");
    static final BigDecimal SUPPLEMENT_WEIGHT = new BigDecimal("0.30");
    /** The weighted sum is normalized to 0..1 and then shown on a 100-point scale. */
    static final BigDecimal SCORE_SCALE = new BigDecimal("100");
    private static final Duration WINDOW = Duration.ofDays(7);
    private static final Map<String, String> CATEGORY_ALIASES = Map.of(
            "TASK_REBATE", "刷单返利诈骗",
            "FAKE_INVESTMENT", "虚假投资理财诈骗",
            "IMPERSONATION_LOAN", "冒充亲友借款诈骗");

    private final SubmissionAccess access;
    private final CommunityRepository community;
    private final CommunityConfig.ReviewClock clock;
    private final SignedCursor cursors = new SignedCursor();

    public RankingService(SubmissionAccess access, CommunityRepository community, CommunityConfig.ReviewClock clock) {
        this.access = access;
        this.community = community;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CommunityViews.RankPage ranking(Account account, String category, String asOfParam, String cursor,
                                           int limit) {
        return ranking(account, category, "", asOfParam, cursor, limit, true);
    }

    /** Admin and community share exactly the same weighted rule; only the role gate differs. */
    @Transactional(readOnly = true)
    public CommunityViews.RankPage adminRanking(Account account, String category, String asOf, int limit) {
        return ranking(account, category, "", asOf, null, limit, false);
    }

    @Transactional(readOnly = true)
    public CommunityViews.RankPage adminRanking(Account account, String category, String search, String asOf, int limit) {
        return ranking(account, category, CommunityService.searchTerm(search).toLowerCase(java.util.Locale.ROOT),
                asOf, null, limit, false);
    }

    private CommunityViews.RankPage ranking(Account account, String category, String search, String asOfParam, String cursor,
                                            int limit, boolean volunteerOnly) {
        // Community callers must be active volunteers; admin callers are gated by the security layer so the same
        // weighted rule can be reused without requiring a volunteer membership.
        if (volunteerOnly) access.account(account, false, true);
        if (limit < 1 || limit > 100) throw new ApiException(400, "INVALID_REQUEST", "分页大小必须在 1 到 100 之间");
        String normalized = normalizeCategory(category);
        Instant asOf = parseAsOf(asOfParam);
        int offset = 0;
        String scope = "COMMUNITY_RANKING|weighted7d|" + (normalized == null ? "" : normalized);
        if (cursor != null && !cursor.isBlank()) {
            String[] key = cursors.decode(scope, account.id(), cursor)
                    .orElseThrow(ApiException::invalidCursor).split(":");
            asOf = Instant.ofEpochMilli(Long.parseLong(key[0]));
            offset = Integer.parseInt(key[1]);
        }
        Instant from = asOf.minus(WINDOW);
        List<CommunityRepository.MetricRow> metrics = community.rankingMetrics(from, asOf);
        int maxVoters = metrics.stream().mapToInt(CommunityRepository.MetricRow::voters7d).max().orElse(0);
        int maxComments = metrics.stream().mapToInt(CommunityRepository.MetricRow::comments7d).max().orElse(0);
        int maxSupplements = metrics.stream().mapToInt(CommunityRepository.MetricRow::supplements7d).max().orElse(0);
        List<Ranked> ranked = new ArrayList<>();
        for (var row : metrics) {
            ranked.add(new Ranked(row, score(row, maxVoters, maxComments, maxSupplements)));
        }
        ranked.sort(Comparator.comparing(Ranked::score).reversed()
                .thenComparing(entry -> entry.row().topicId()));
        List<Ranked> filtered = ranked.stream()
                .filter(entry -> normalized == null || normalized.equals(normalizeCategory(entry.row().category())))
                .filter(entry -> search.isEmpty() || java.util.Objects.toString(entry.row().title(), normalizeCategory(entry.row().category()))
                        .toLowerCase(java.util.Locale.ROOT).contains(search)).toList();
        int end = Math.min(filtered.size(), offset + limit);
        List<CommunityViews.RankView> items = new ArrayList<>();
        for (int index = offset; index < end; index++) {
            Ranked entry = filtered.get(index);
            var row = entry.row();
            items.add(new CommunityViews.RankView(Long.toString(row.topicId()),
                    ranked.indexOf(entry) + 1, row.category(), entry.score().toPlainString(), row.voters7d(),
                    row.comments7d(), row.supplements7d(), row.likeCount7d(), row.lastDiscussionAt(), asOf, row.title()));
        }
        String next = end < filtered.size() ? cursors.encode(scope, account.id(), asOf.toEpochMilli() + ":" + end)
                : null;
        return new CommunityViews.RankPage(items, next, asOf);
    }

    private BigDecimal score(CommunityRepository.MetricRow row, int maxVoters, int maxComments, int maxSupplements) {
        BigDecimal voters = ratio(row.voters7d(), maxVoters).multiply(VOTER_WEIGHT);
        BigDecimal comments = ratio(row.comments7d(), maxComments).multiply(COMMENT_WEIGHT);
        BigDecimal supplements = ratio(row.supplements7d(), maxSupplements).multiply(SUPPLEMENT_WEIGHT);
        return voters.add(comments).add(supplements).multiply(SCORE_SCALE).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal ratio(int value, int max) {
        if (max <= 0) return BigDecimal.ZERO;
        return BigDecimal.valueOf(value).divide(BigDecimal.valueOf(max), 12, RoundingMode.HALF_UP);
    }

    private Instant parseAsOf(String value) {
        if (value == null || value.isBlank()) return clock.now();
        try {
            Instant parsed = Instant.parse(value);
            return parsed;
        } catch (java.time.format.DateTimeParseException ex) {
            throw new ApiException(400, "INVALID_REQUEST", "asOf 必须是 UTC ISO-8601 时间");
        }
    }

    private static String normalizeCategory(String category) {
        if (category == null || category.isBlank()) return null;
        String mapped = CATEGORY_ALIASES.getOrDefault(category, category);
        int length = mapped.codePointCount(0, mapped.length());
        if (length < 2 || length > 32) {
            throw new ApiException(422, "VALIDATION_FAILED", "分类参数不合法");
        }
        return mapped;
    }

    private record Ranked(CommunityRepository.MetricRow row, BigDecimal score) {}

    static Map<String, BigDecimal> weights() {
        Map<String, BigDecimal> weights = new LinkedHashMap<>();
        weights.put("independentValidVoters", VOTER_WEIGHT);
        weights.put("visibleComments", COMMENT_WEIGHT);
        weights.put("adoptedEffectiveSupplements", SUPPLEMENT_WEIGHT);
        return weights;
    }
}
