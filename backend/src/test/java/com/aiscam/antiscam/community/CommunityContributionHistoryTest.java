package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.SubmissionAccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CommunityContributionHistoryTest {
    private static final Account VOLUNTEER = new Account("7", "synthetic", UserRole.USER);
    private final SubmissionAccess access = mock(SubmissionAccess.class);
    private final CommunityRepository community = mock(CommunityRepository.class);
    private final CommunityService service = new CommunityService(access, community, mock(ReviewRepository.class),
            new ObjectMapper(), new CommunityConfig.ReviewClock(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)),
            mock(CommunityWorkflowRepository.class));

    @BeforeEach
    void admit() {
        when(access.account(VOLUNTEER, false, true)).thenReturn(7L);
        when(community.admittedByTopic(42L)).thenReturn(Optional.of(new CommunityRepository.AdmittedCase(
                1, 42, 23, 7, "TASK_REBATE", "合成案例", 4, false, List.of(), Instant.EPOCH)));
    }

    @Test
    void hidesPendingOrRejectedTextFromOtherMembersUntilModerationAndMergeSucceed() {
        var other = new Account("8","other",UserRole.USER);
        when(access.account(other,false,true)).thenReturn(8L);
        when(community.contributions(42,null,0,21)).thenReturn(List.of(
                row(12,"待审核的用户原话", "QUEUED","RUNNING",null,List.of()),
                row(11,"审核拒绝的用户原话", "FAILED","SUCCEEDED","CONTENT_REJECTED",List.of()),
                row(10,"正常已审核建议", "SUCCEEDED","SUCCEEDED",null,List.of("19"))));
        var rows = service.contributions(other,"42",null,20).items();
        assertFalse(rows.get(0).text().contains("用户原话"));
        assertFalse(rows.get(1).text().contains("用户原话"));
        assertEquals("正常已审核建议",rows.get(2).text());
    }

    @Test
    void returnsSavedTextWithActualJobFailureAndExactReviewLinks() {
        when(community.contributions(42, null, 0, 21)).thenReturn(List.of(
                row(12, "补充联系方式 13812345678", "SUCCEEDED", "SUCCEEDED", null, List.of("19", "20")),
                row(11, "合成补充建议", "QUEUED", "FAILED", "MODEL_OUTPUT_INVALID", List.of()),
                row(10, "", "QUEUED", null, "INPUT_UNSAFE_PENDING", List.of())));
        var page = service.contributions(VOLUNTEER, "42", null, 20);
        verify(access).account(VOLUNTEER, false, true);
        assertEquals("补充联系方式 138****5678", page.items().get(0).text());
        assertEquals(List.of("19", "20"), page.items().get(0).reviewIds());
        assertEquals("FAILED", page.items().get(1).jobStatus());
        assertEquals("MODEL_OUTPUT_INVALID", page.items().get(1).errorCode());
        assertEquals(CommunityRedactor.PENDING_DISPLAY, page.items().get(2).text());
        assertNull(page.nextCursor());
    }

    @Test
    void paginatesByCreatedTimeAndIdAndBindsCursorToTheCaseAndViewer() {
        when(community.contributions(42, null, 0, 2)).thenReturn(List.of(
                row(12, "新建议", "SUCCEEDED", "SUCCEEDED", null, List.of()),
                row(11, "旧建议", "QUEUED", "QUEUED", null, List.of())));
        var first = service.contributions(VOLUNTEER, "42", null, 1);
        assertEquals(1, first.items().size());
        assertNotNull(first.nextCursor());
        when(community.contributions(42, Instant.EPOCH, 12, 2)).thenReturn(List.of());
        service.contributions(VOLUNTEER, "42", first.nextCursor(), 1);
        verify(community).contributions(42, Instant.EPOCH, 12, 2);
        assertThrows(ApiException.class, () -> service.contributions(
                new Account("8", "another", UserRole.USER), "42", first.nextCursor(), 1));
    }

    @Test
    void refusesUnadmittedCasesAndReadersWithoutVolunteerAccess() {
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.contributions(VOLUNTEER, "99", null, 20)).status);
        doThrow(new ApiException(403, "FORBIDDEN", "需要志愿者资格"))
                .when(access).account(VOLUNTEER, false, true);
        assertEquals(403, assertThrows(ApiException.class,
                () -> service.contributions(VOLUNTEER, "42", null, 20)).status);
        verify(community, never()).contributions(anyLong(), any(), anyLong(), anyInt());
    }

    private static CommunityRepository.ContributionHistoryRow row(long id, String body, String status,
            String jobStatus, String errorCode, List<String> reviewIds) {
        return new CommunityRepository.ContributionHistoryRow(id, 7, 23, body, status, jobStatus, errorCode,
                reviewIds, Instant.EPOCH);
    }
}
