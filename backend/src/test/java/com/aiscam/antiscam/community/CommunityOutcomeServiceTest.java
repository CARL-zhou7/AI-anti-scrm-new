package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.domain.User;
import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.SubmissionAccess;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CommunityOutcomeServiceTest {
    private static final Account ADMIN = new Account("7", "synthetic-admin", UserRole.ADMIN);
    private static final Account VOLUNTEER = new Account("8", "synthetic-volunteer", UserRole.USER);
    private static final String HASH = "a".repeat(64);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CommunityRepository community = mock(CommunityRepository.class);
    private final SubmissionAccess access = mock(SubmissionAccess.class);
    private final UserRepository users = mock(UserRepository.class);
    private final CommunityOutcomeService service = new CommunityOutcomeService(jdbc, community, access, users,
            new CommunityConfig.ReviewClock(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)));

    @Test
    void groupsNamedCasesByIdAndQueriesOnlyActiveIndependentlyPassedOutcomes() throws Exception {
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true, true, true, true, false);
        when(rows.getString("topic_id")).thenReturn("11", "12", "12", "13");
        when(rows.getString("approved_title")).thenReturn("合成案例", "合成案例", "合成案例", "空白记录");
        when(rows.getString("review_id")).thenReturn("21", "22", "23", null);
        when(rows.getString("outcome_title")).thenReturn("时间核对", "日期补充", "来源说明");
        when(jdbc.query(anyString(),
                ArgumentMatchers.<ResultSetExtractor<List<CommunityOutcomeService.OutcomeGroup>>>any()))
                .thenAnswer(call -> {
                    String sql = call.getArgument(0);
                    assertTrue(sql.contains("cc.approved_title_version_id = cc.source_version_id"));
                    assertTrue(sql.contains("cc.status = 'VISIBLE'"));
                    assertTrue(sql.contains("o.state = 'ACTIVE'"));
                    assertTrue(sql.contains("r.status = 'PASSED' AND d.decision = 'PASS' AND p.status = 'ACCEPTED'"));
                    assertTrue(sql.contains("r.frozen_hash = o.frozen_hash"));
                    return call.<ResultSetExtractor<List<CommunityOutcomeService.OutcomeGroup>>>getArgument(1)
                            .extractData(rows);
                });

        var groups = service.groups(VOLUNTEER);
        verify(access).account(VOLUNTEER, false, true);
        assertEquals(List.of("11", "12", "13"), groups.stream().map(CommunityOutcomeService.OutcomeGroup::topicId).toList());
        assertEquals(List.of("时间核对"), groups.get(0).outcomes().stream().map(CommunityOutcomeService.Outcome::title).toList());
        assertEquals(List.of("日期补充", "来源说明"),
                groups.get(1).outcomes().stream().map(CommunityOutcomeService.Outcome::title).toList());
        assertTrue(groups.get(2).outcomes().isEmpty());
    }

    @Test
    void requiresVolunteerReadAccessAndAdminApprovalOfSafeTitles() {
        doThrow(new ApiException(403, "FORBIDDEN", "需要志愿者资格"))
                .when(access).account(VOLUNTEER, false, true);
        assertEquals(403, assertThrows(ApiException.class, () -> service.groups(VOLUNTEER)).status);
        assertEquals(403, assertThrows(ApiException.class,
                () -> service.retain(VOLUNTEER, "11", "21", HASH, "时间核对")).status);

        allowAdmin();
        assertEquals(422, assertThrows(ApiException.class,
                () -> service.approveTitle(ADMIN, "11", "31", "sample@example.invalid")).status);
        verifyNoInteractions(jdbc, community);
        when(jdbc.update(contains("source_version_id = ? AND status = 'VISIBLE'"), eq("合成案例"), eq(11L), eq(31L)))
                .thenReturn(1);
        service.approveTitle(ADMIN, "11", "31", " 合成案例 ");
        verify(community).insertAudit(eq(7L), eq("ADMIN"), eq("COMMUNITY_TITLE_APPROVED"),
                eq("case_version:31"), anyString(), eq("APPROVED"), anyString(), anyString(), eq(Instant.EPOCH));
    }

    @Test
    void keepsAnExplicitRetentionAndWithdrawalForTheExactReviewAndCase() {
        allowAdmin();
        String title = "时间核对";
        when(jdbc.update(argThat((String sql) -> sql.contains("p.source_contribution_id IS NOT NULL")
                        && sql.contains("r.status = 'PASSED' AND d.decision = 'PASS' AND p.status = 'ACCEPTED'")
                        && sql.contains("r.id = ? AND r.frozen_hash = ?")
                        && sql.contains("prior.proposal_id IS NULL")),
                eq(title), eq(7L), eq(Instant.EPOCH), eq(11L), eq(21L), eq(HASH))).thenReturn(0, 1, 0);
        assertEquals(409, assertThrows(ApiException.class, () -> service.retain(ADMIN, "11", "21", HASH, title)).status);
        verify(community, never()).insertAudit(any(), any(), any(), any(), any(), any(), any(), any(), any());

        service.retain(ADMIN, "11", "21", HASH, title);
        verify(community).insertAudit(eq(7L), eq("ADMIN"), eq("COMMUNITY_OUTCOME_RETAINED"),
                eq("review:21"), eq("UNRETAINED"), eq("ACTIVE"), anyString(), anyString(), eq(Instant.EPOCH));

        when(jdbc.update(contains("state = 'WITHDRAWN'"), eq(Instant.EPOCH), eq(11L), eq(21L))).thenReturn(1);
        assertEquals(404, assertThrows(ApiException.class, () -> service.withdraw(ADMIN, "12", "21")).status);
        service.withdraw(ADMIN, "11", "21");
        verify(community).insertAudit(eq(7L), eq("ADMIN"), eq("COMMUNITY_OUTCOME_WITHDRAWN"),
                eq("review:21"), eq("ACTIVE"), eq("WITHDRAWN"), anyString(), anyString(), eq(Instant.EPOCH));
        assertEquals(409, assertThrows(ApiException.class, () -> service.retain(ADMIN, "11", "21", HASH, title)).status);
    }

    private void allowAdmin() {
        User admin = mock(User.class);
        when(admin.getId()).thenReturn(7L);
        when(admin.getUsername()).thenReturn(ADMIN.username());
        when(admin.getRole()).thenReturn(UserRole.ADMIN);
        when(users.findById(7L)).thenReturn(Optional.of(admin));
    }
}
