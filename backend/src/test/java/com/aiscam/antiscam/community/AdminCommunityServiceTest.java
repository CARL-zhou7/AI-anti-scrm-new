package com.aiscam.antiscam.community;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminCommunityServiceTest {
    private final CommunityRepository community = mock(CommunityRepository.class);
    private final AdminCommunityService service = new AdminCommunityService(community,
            new CommunityConfig.ReviewClock(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)));

    @Test
    void includesSubmitterFullSuggestionFrozenCaseAndOnlyTheCitedRedactedSources() {
        var contribution = contribution("补充：对方另一个号码是 13812345678。", 41L, "INVALID_MODEL_OUTPUT");
        when(community.pendingContributions(20)).thenReturn(List.of(new CommunityRepository.PendingContributionRow(
                contribution, "synthetic-volunteer", "TASK_REBATE", "刷单返利诈骗", "案例中留有号码 13900003333。",
                List.of(new CommunityViews.Source("5", "TESTIMONY", "收款卡号 6222020200112233445", null),
                        new CommunityViews.Source("6", "DOCUMENT", "未被引用的材料", null)), "FAILED")));

        var row = service.pendingContributions(20).getFirst();
        assertEquals("synthetic-volunteer", row.authorName());
        assertEquals("7", row.authorId());
        assertEquals("23", row.versionId());
        assertEquals("补充：对方另一个号码是 138****5678。", row.text());
        assertEquals("案例中留有号码 139****3333。", row.caseText());
        assertEquals(List.of("5"), row.sources().stream().map(CommunityViews.Source::id).toList());
        assertFalse(row.sources().getFirst().quote().contains("6222020200112233445"));
        assertEquals("19", row.sourceCommentId());
        assertEquals("刷单返利诈骗", row.caseTitle());
        assertEquals(Instant.EPOCH, row.createdAt());
        assertTrue(row.retryable());
    }

    @Test
    void keepsUnsafeOrMissingContentAsAPlaceholderAndDoesNotOfferAnUnavailableRetry() {
        when(community.pendingContributions(20)).thenReturn(List.of(new CommunityRepository.PendingContributionRow(
                contribution("", null, "INPUT_UNSAFE_PENDING"), "synthetic-volunteer", "TASK_REBATE", "刷单返利诈骗", null,
                List.of(), null)));
        var row = service.pendingContributions(20).getFirst();
        assertEquals(CommunityRedactor.PENDING_DISPLAY, row.text());
        assertNull(row.caseText());
        assertFalse(row.retryable());
        assertTrue(row.sources().isEmpty());
    }

    private static CommunityRepository.ContributionRow contribution(String body, Long jobId, String error) {
        return new CommunityRepository.ContributionRow(11, 42, 23, 23, 7, body, List.of("5"), 19L,
                "QUEUED", jobId, error, Instant.EPOCH, Instant.EPOCH.plusSeconds(60));
    }
}
