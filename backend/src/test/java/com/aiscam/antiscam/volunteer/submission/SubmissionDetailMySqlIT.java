package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.agent.LlmClient;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.MembershipService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Phase-1 submission detail fields: scenario titles and per-check job status; guided revision permissions. */
@Testcontainers
@DataJpaTest(showSql = false, properties = {"MYSQL_APP_PASSWORD=test-only",
        "app.content.voice-store=target/test-voice"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({SubmissionService.class, RevisionAssistService.class, SubmissionAccess.class,
        SubmissionRepository.class, CaseReviewService.class, CaseReviewRepository.class,
        DomainJobRepository.class, MembershipService.class, VoiceTranscriptService.class,
        VoiceTranscriptRepository.class, VoiceAudioStore.class, JacksonAutoConfiguration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SubmissionDetailMySqlIT {
    private static final Account OWNER = new Account("7", "sampleA", UserRole.USER);
    private static final Account OTHER = new Account("8", "sampleB", UserRole.USER);

    private static MySQLContainer<?> isolated() {
        return new MySQLContainer<>("mysql:8.0.45")
                .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_bin")
                .withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true");
    }

    @Container static MySQLContainer<?> mysql = isolated();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws Exception {
        Flyway.configure().dataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword()).load().migrate();
        try (var connection = mysql.createConnection(""); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO sys_user(id, username, password_hash, role, created_at) VALUES
                    (7, 'sampleA', 'fixture', 'USER', UTC_TIMESTAMP(3)),
                    (8, 'sampleB', 'fixture', 'USER', UTC_TIMESTAMP(3)),
                    (9, 'sampleAdmin', 'fixture', 'ADMIN', UTC_TIMESTAMP(3))
                    """);
            statement.executeUpdate("""
                    INSERT INTO volunteer_membership(user_id,status,row_version,changed_by,changed_at,created_at,updated_at)
                    SELECT id,'ACTIVE',1,9,created_at,created_at,created_at FROM sys_user WHERE id IN (7,8)
                    """);
        }
        properties.add("spring.datasource.url", mysql::getJdbcUrl);
        properties.add("spring.datasource.username", mysql::getUsername);
        properties.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired SubmissionService cases;
    @Autowired RevisionAssistService revisionAssist;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @MockitoBean LlmClient llm;

    private ObjectNode input() {
        var body = mapper.createObjectNode().put("requestKey", UUID.randomUUID().toString()).put("text", "合成样本")
                .put("category", "TASK_REBATE");
        body.putArray("sources").addObject().put("type", "TESTIMONY").put("quote", "样本摘录").put("locator", "甲");
        return body;
    }

    @Test
    void detailAndActivityUseTheFraudScenarioNameAndExposeCheckJobs() {
        var submitted = cases.submit(OWNER, null, input());
        var detail = cases.detail(OWNER, submitted.topicId(), null);
        assertEquals("刷单返利诈骗", detail.category());
        assertEquals("QUEUED", detail.contentCheckStatus());
        assertEquals("QUEUED", detail.completenessCheckStatus());
        var activity = cases.list(OWNER, "SUBMISSION", null, 20).items().stream()
                .filter(item -> item.targetId().equals(submitted.topicId())).findFirst().orElseThrow();
        assertEquals("刷单返利诈骗", activity.title());
        jdbc.update("UPDATE domain_job SET status = 'RUNNING' WHERE kind = 'CONTENT' AND business_key = ?",
                "case_version:" + submitted.versionId());
        jdbc.update("UPDATE domain_job SET status = 'FAILED', last_error_code = 'MODEL_UNAVAILABLE' "
                + "WHERE kind = 'COMPLETENESS' AND business_key = ?", "case_version:" + submitted.versionId());
        var running = cases.detail(OWNER, submitted.topicId(), null);
        assertEquals("RUNNING", running.contentCheckStatus());
        assertEquals("FAILED", running.completenessCheckStatus());
    }

    @Test
    void suspendedVolunteerAndForeignOwnerCannotUseTheRevisionAssistant() {
        var submitted = cases.submit(OWNER, null, input());
        jdbc.update("UPDATE volunteer_membership SET status='SUSPENDED' WHERE user_id=8");
        try {
            var body = mapper.createObjectNode().put("baseVersionId", submitted.versionId());
            assertThrows(ApiException.class, () -> revisionAssist.start(OTHER, submitted.topicId(), body));
            assertThrows(ApiException.class, () -> revisionAssist.suggest(OTHER, submitted.topicId(), body));
        } finally {
            jdbc.update("UPDATE volunteer_membership SET status='ACTIVE' WHERE user_id=8");
        }
    }

    @Test
    void revisionAssistantGeneratesOneSuggestionOnlyAfterCollectedAnswers() {
        var submitted = cases.submit(OWNER, null, input());
        var start = revisionAssist.start(OWNER, submitted.topicId(),
                mapper.createObjectNode().put("baseVersionId", submitted.versionId()));
        assertTrue(start.questions().isEmpty());
        assertTrue(start.note().contains("没有需要追问"));

        var answers = mapper.createObjectNode().put("baseVersionId", submitted.versionId());
        answers.putArray("answers").addObject().put("question", "对方如何联系？")
                .put("answer", "对方通过电话联系我，并要求先垫付保证金。");
        when(llm.completeJson(any())).thenReturn(
                "{\"text\":\"合成案例正文，对方通过电话联系并要求先垫付保证金，随后失联。\",\"summary\":\"补充了联系方式\"}");
        var suggestion = revisionAssist.suggest(OWNER, submitted.topicId(), answers);
        assertTrue(suggestion.text().contains("电话联系"));
        var request = org.mockito.ArgumentCaptor.forClass(LlmClient.LlmRequest.class);
        verify(llm).completeJson(request.capture());
        assertTrue(request.getValue().prompt().contains("对方通过电话联系我"));

        var empty = mapper.createObjectNode().putArray("answers");
        assertThrows(ApiException.class, () -> revisionAssist.suggest(OWNER, submitted.topicId(), empty));
        verifyNoMoreInteractions(llm);
    }

    @Test
    void revisionAssistantModelOutputMustBeStructuredBeforeItReachesTheClient() {
        var submitted = cases.submit(OWNER, null, input());
        var answers = mapper.createObjectNode().put("baseVersionId", submitted.versionId());
        answers.putArray("answers").addObject().put("question", "对方如何联系？").put("answer", "电话联系并垫付。");
        when(llm.completeJson(any())).thenReturn("not json");
        var failure = assertThrows(ApiException.class,
                () -> revisionAssist.suggest(OWNER, submitted.topicId(), answers));
        assertEquals(502, failure.status, failure.getMessage());
    }
}
