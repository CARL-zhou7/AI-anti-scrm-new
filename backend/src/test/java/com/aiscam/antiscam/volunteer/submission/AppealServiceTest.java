package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AppealServiceTest {
    private static final String KEY = "dbcad60c-f193-4a66-8d59-8c91aef4f619";
    private final ObjectMapper mapper = new ObjectMapper();
    private final SubmissionAccess access = mock(SubmissionAccess.class);
    private final SubmissionRepository cases = mock(SubmissionRepository.class);
    private final CaseReviewService reviews = mock(CaseReviewService.class);
    private final CaseReviewRepository issues = mock(CaseReviewRepository.class);
    private final AppealService service = new AppealService(access, cases, reviews, issues);
    private final Account account = new Account("7", "sample", com.aiscam.antiscam.auth.domain.UserRole.USER);
    private final CaseTopic topic = new CaseTopic(7, "TASK_REBATE", Instant.EPOCH);
    private CaseVersion revision;

    @BeforeEach
    void setUp() throws Exception {
        topic.id = 12L;
        topic.currentDraftId = 23L;
        topic.status = "RETURNED";
        var input = CaseInput.parse(mapper.readTree("""
                {"category":"TASK_REBATE","text":"合成材料","sources":[],"requestKey":"%s"}
                """.formatted(KEY)), false);
        revision = new CaseVersion(topic, null, input, Instant.EPOCH);
        revision.id = 23L;
        when(access.account(account, true, false)).thenReturn(7L);
        when(cases.owned(7, 12)).thenReturn(topic);
        when(cases.version(7, 12L, 23)).thenReturn(revision);
        when(reviews.review(23)).thenReturn(new CaseReviewService.Review(ContentVerdict.REJECT, null, List.of(),
                List.of()));
    }

    private String body(String reason) {
        return "{\"versionId\":\"23\",\"reason\":\"" + reason + "\",\"requestKey\":\"" + KEY + "\"}";
    }

    @Test
    void createsOneIssueForAProcessedDecisionAndRecordsTheReceipt() throws Exception {
        when(issues.openAppeal(7, 23)).thenReturn(Optional.empty());
        when(issues.createAppeal(eq(7L), eq(12L), eq(23L), eq("合成理由"), any())).thenReturn(77L);
        when(issues.appeal(77, 7)).thenReturn(Optional.of(new CaseReviewRepository.AppealRow(77, "APPEAL", 12, 23,
                "合成理由", "OPEN", 0, null, null)));
        var issue = service.submit(account, "12", mapper.readTree(body("合成理由")));
        assertEquals("77", issue.issueId());
        assertEquals("OPEN", issue.status());
        assertEquals("12", issue.targetId());
        verify(issues).createAppeal(eq(7L), eq(12L), eq(23L), eq("合成理由"), any());
        verify(cases).recordReceipt(eq("USER:7"), eq("POST /cases/12/appeals"), eq(KEY), any(), eq("77"), any());
    }

    @Test
    void sameRequestKeySameContentReplaysWithoutCreatingAnotherIssue() throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(("23\n合成理由\n" + KEY).getBytes(StandardCharsets.UTF_8));
        when(cases.receipt("USER:7", "POST /cases/12/appeals", KEY))
                .thenReturn(Optional.of(new SubmissionRepository.Receipt(hash, 77)));
        when(issues.appeal(77, 7)).thenReturn(Optional.of(new CaseReviewRepository.AppealRow(77, "APPEAL", 12, 23,
                "合成理由", "OPEN", 0, null, null)));
        assertEquals("77", service.submit(account, "12", mapper.readTree(body("合成理由"))).issueId());
        verify(issues, never()).createAppeal(anyLong(), anyLong(), anyLong(), any(), any());
        verify(cases, never()).recordReceipt(any(), any(), any(), any(), any(), any());
    }

    @Test
    void changedContentUnderTheSameKeyAndUnprocessedDecisionsAreConflicts() throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(("23\n原理由\n" + KEY).getBytes(StandardCharsets.UTF_8));
        when(cases.receipt("USER:7", "POST /cases/12/appeals", KEY))
                .thenReturn(Optional.of(new SubmissionRepository.Receipt(hash, 77)));
        var conflict = assertThrows(ApiException.class,
                () -> service.submit(account, "12", mapper.readTree(body("合成理由"))));
        assertEquals(409, conflict.status);
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.code);

        when(cases.receipt(any(), any(), any())).thenReturn(Optional.empty());
        topic.status = "PRIVATE";
        when(reviews.review(23)).thenReturn(new CaseReviewService.Review(ContentVerdict.PENDING, null, List.of(),
                List.of()));
        var unavailable = assertThrows(ApiException.class,
                () -> service.submit(account, "12", mapper.readTree(body("合成理由"))));
        assertEquals(409, unavailable.status);
        assertEquals("APPEAL_NOT_AVAILABLE", unavailable.code);
    }

    @Test
    void duplicateOpenAppealAndInvalidBodiesAreRejected() throws Exception {
        when(issues.openAppeal(7, 23)).thenReturn(Optional.of(77L));
        var duplicate = assertThrows(ApiException.class,
                () -> service.submit(account, "12", mapper.readTree(body("合成理由"))));
        assertEquals(409, duplicate.status);
        assertEquals("APPEAL_EXISTS", duplicate.code);
        assertThrows(ApiException.class, () -> service.submit(account, "12",
                mapper.readTree("{\"versionId\":\"23\",\"requestKey\":\"" + KEY + "\"}")));
        assertThrows(ApiException.class, () -> service.submit(account, "12",
                mapper.readTree(body("合成理由").replace("versionId", "targetId"))));
    }
}
