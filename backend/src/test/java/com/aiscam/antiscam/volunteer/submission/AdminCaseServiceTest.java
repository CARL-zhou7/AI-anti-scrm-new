package com.aiscam.antiscam.volunteer.submission;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AdminCaseServiceTest {
    @Mock SubmissionRepository cases;
    @Mock CaseReviewService reviews;
    @InjectMocks AdminCaseService service;

    private CaseTopic topic() {
        var topic = new CaseTopic(7, "冒充公检法诈骗", Instant.parse("2026-12-08T10:00:00Z"));
        topic.id = 5L;
        topic.currentDraftId = 9L;
        topic.status = "RETURNED";
        return topic;
    }

    private CaseVersion version() {
        var version = new CaseVersion();
        version.id = 9L;
        version.topicId = 5L;
        version.createdBy = 7L;
        version.versionNo = 1;
        version.privateText = "合成案例：联系人 13800138000，邮箱 sample@example.com，身份证 110101199001011234。";
        version.createdAt = Instant.parse("2026-12-08T10:00:00Z");
        return version;
    }

    @Test
    void adminGetsARedactedReadOnlyView() {
        var topic = topic();
        var version = version();
        var evidence = new CaseEvidence(version, new CaseInput.Source("TESTIMONY", null, "电话 13800138000"));
        evidence.id = 11L;
        when(cases.topic(5)).thenReturn(topic);
        when(cases.versionInTopic(5, 9)).thenReturn(version);
        when(cases.evidence(version)).thenReturn(List.of(evidence));
        when(reviews.review(9)).thenReturn(new CaseReviewService.Review(
                ContentVerdict.PASS, 4, List.of("补充材料 13800138000"), List.of("对方账号 6222020202020202")));

        var view = service.detail(new Account("2", "admin", UserRole.ADMIN), "5", null);

        assertEquals("5", view.topicId());
        assertEquals("9", view.versionId());
        assertEquals("RETURNED", view.visibility());
        assertEquals("PASS", view.reviewVerdict());
        assertEquals(4, view.stars());
        assertFalse(view.text().contains("13800138000"));
        assertFalse(view.text().contains("sample@example.com"));
        assertFalse(view.text().contains("110101199001011234"));
        assertTrue(view.text().contains("[已脱敏]"));
        assertFalse(view.sources().get(0).quote().contains("13800138000"));
        assertFalse(view.missing().get(0).contains("13800138000"));
        assertFalse(view.questions().get(0).contains("6222020202020202"));
    }

    @Test
    void historicalVersionIsPrivateAndAUserCannotReadTheGovernanceView() {
        var topic = topic();
        var historical = version();
        topic.currentDraftId = 10L;
        when(cases.topic(5)).thenReturn(topic);
        when(cases.versionInTopic(5, 9)).thenReturn(historical);
        when(cases.evidence(historical)).thenReturn(List.of());
        when(reviews.review(9)).thenReturn(new CaseReviewService.Review(
                ContentVerdict.PENDING, null, List.of(), List.of()));

        assertEquals("PRIVATE", service.detail(new Account("2", "admin", UserRole.ADMIN), "5", "9").visibility());
        var denied = assertThrows(ApiException.class,
                () -> service.detail(new Account("7", "sample", UserRole.USER), "5", null));
        assertEquals(403, denied.status);
    }
}
