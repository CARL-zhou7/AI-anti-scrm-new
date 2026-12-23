package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.MembershipService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@DataJpaTest(showSql = false, properties = {"MYSQL_APP_PASSWORD=test-only",
        "app.content.voice-store=target/test-voice", "app.v4.case-check.retry-backoff-seconds=1"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({SubmissionService.class, SubmissionAccess.class, SubmissionRepository.class, CaseReviewService.class,
        CaseReviewRepository.class, DomainJobRepository.class, VoiceTranscriptService.class,
        VoiceTranscriptRepository.class, VoiceAudioStore.class, CaseCheckExecutor.class, AppealService.class,
        MembershipService.class, JacksonAutoConfiguration.class, CaseReviewMySqlIT.FakeModelConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CaseReviewMySqlIT {
    private static final Account OWNER = new Account("7", "sampleA", UserRole.USER);
    private static final Account OTHER = new Account("8", "sampleB", UserRole.USER);
    private static final String KEY = "dbcad60c-f193-4a66-8d59-8c91aef4f619";

    @TestConfiguration
    static class FakeModelConfig {
        @Bean FakeModel caseCheckModel() { return new FakeModel(); }
    }

    static class FakeModel implements CaseCheckModel {
        volatile Function<String, Content> content = text -> new Content(ContentVerdict.PASS, "合成理由",
                List.of("quote"));
        volatile Function<String, Completeness> completeness = text -> new Completeness(2, List.of("缺少金额"),
                "金额是多少？");

        @Override public Content content(String text, List<Evidence> sources) { return content.apply(text); }
        @Override public Completeness completeness(String text, List<Evidence> sources, List<String> answers,
                int round) { return completeness.apply(text + "|" + round); }
    }

    private static MySQLContainer<?> isolated() {
        return new MySQLContainer<>("mysql:8.0.45")
                .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_bin")
                .withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true");
    }

    @Container static MySQLContainer<?> mysql = isolated();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws Exception {
        Flyway.configure().dataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword())
                .target("63").load().migrate();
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
    @Autowired CaseReviewService reviews;
    @Autowired CaseCheckExecutor executor;
    @Autowired DomainJobRepository jobs;
    @Autowired AppealService appeals;
    @Autowired FakeModel model;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    @org.junit.jupiter.api.BeforeEach
    void clearQueuedJobs() {
        jdbc.update("DELETE FROM domain_job WHERE status IN ('QUEUED','RUNNING')");
    }

    private ObjectNode input(String base, String text, boolean sourced) {
        var body = mapper.createObjectNode().put("requestKey", UUID.randomUUID().toString()).put("text", text);
        var sources = body.putArray("sources");
        if (sourced) sources.addObject().put("type", "TESTIMONY").put("quote", "样本摘录").put("locator", "甲");
        if (base == null) body.put("category", "TASK_REBATE");
        else body.put("baseVersionId", base).putArray("answers");
        return body;
    }

    private ObjectNode answer(String base, String text, List<String> answers) {
        var body = input(base, text, true);
        var array = body.putArray("answers");
        answers.forEach(array::add);
        return body;
    }

    @Test
    void duplicateCompletionIsFencedByTheCurrentLease() {
        var result = cases.submit(OWNER, null, input(null, "合成样本", true));
        Instant now = Instant.now();
        var claim = jobs.claim("CONTENT", 1, now, now.plusSeconds(60)).getFirst();
        var content = new CaseCheckModel.Content(ContentVerdict.PASS, "合成通过", List.of());
        assertTrue(reviews.completeContent(claim, content));
        assertFalse(reviews.completeContent(claim, content));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM case_check WHERE version_id=? AND kind='CONTENT'",
                Integer.class, Long.parseLong(result.versionId())));
    }

    @Test
    void checksDecideEligibilityButNeverPublishUnsourcedOrLowStarDrafts() {
        model.content = text -> new CaseCheckModel.Content(ContentVerdict.PASS, "合成通过", List.of());
        model.completeness = text -> new CaseCheckModel.Completeness(4, List.of(), "");
        var sourced = cases.submit(OWNER, null, input(null, "有来源的合成样本", true));
        executor.runOnce();
        var approved = cases.detail(OWNER, sourced.topicId(), null);
        assertEquals("PASS", approved.reviewVerdict());
        assertEquals(4, approved.stars());
        assertEquals("PRIVATE", approved.visibility());

        model.completeness = text -> new CaseCheckModel.Completeness(5, List.of(), "");
        var unsourced = cases.submit(OWNER, null, input(null, "无来源的合成样本", false));
        executor.runOnce();
        var capped = cases.detail(OWNER, unsourced.topicId(), null);
        assertEquals("PASS", capped.reviewVerdict());
        assertEquals(3, capped.stars(), "无来源的完整度封顶三星");
        assertEquals("PRIVATE", capped.visibility());

        model.completeness = text -> new CaseCheckModel.Completeness(2, List.of("缺少金额"), "金额是多少？");
        var low = cases.submit(OWNER, null, input(null, "两星的合成样本", true));
        executor.runOnce();
        var returned = cases.detail(OWNER, low.topicId(), null);
        assertEquals("RETURNED", returned.visibility());
        assertEquals(List.of("金额是多少？"), returned.questions());

        model.content = text -> new CaseCheckModel.Content(ContentVerdict.HOLD, "合成疑似违规", List.of());
        model.completeness = text -> new CaseCheckModel.Completeness(5, List.of(), "");
        var held = cases.submit(OWNER, null, input(null, "待人工复核的合成样本", true));
        executor.runOnce();
        var heldDetail = cases.detail(OWNER, held.topicId(), null);
        assertEquals("HOLD", heldDetail.reviewVerdict());
        assertEquals("PRIVATE", heldDetail.visibility(), "疑难内容只能私有待复核，不能进入社区");
    }

    @Test
    void lateResultForAnOldRevisionCannotChangeTheCurrentVisibility() {
        model.content = text -> new CaseCheckModel.Content(ContentVerdict.PASS, "合成通过", List.of());
        model.completeness = text -> new CaseCheckModel.Completeness(text.contains("旧稿") ? 2 : 3, List.of(), "");
        var first = cases.submit(OWNER, null, input(null, "旧稿一", true));
        executor.runOnce();
        assertEquals("RETURNED", cases.detail(OWNER, first.topicId(), null).visibility());

        var second = cases.submit(OWNER, first.topicId(), answer(first.versionId(), "旧稿二", List.of()));
        var third = cases.submit(OWNER, first.topicId(), answer(second.versionId(), "新稿三", List.of()));
        // Both revisions are pending when the older one finishes late; only the current draft may decide.
        executor.runOnce();
        var current = cases.detail(OWNER, first.topicId(), null);
        assertEquals(third.versionId(), current.versionId());
        assertEquals("PASS", current.reviewVerdict());
        assertEquals(3, current.stars());
        assertEquals("PRIVATE", current.visibility());
        assertEquals("PRIVATE", jdbc.queryForObject("SELECT status FROM case_topic WHERE id=?",
                String.class, Long.parseLong(first.topicId())));
    }

    @Test
    void fiveDistinctQuestionsAreTheHardCap() {
        model.content = text -> new CaseCheckModel.Content(ContentVerdict.PASS, "合成通过", List.of());
        model.completeness = text -> new CaseCheckModel.Completeness(2, List.of("缺少细节"),
                "问题" + text.substring(text.lastIndexOf('|') + 1));
        var topic = cases.submit(OWNER, null, input(null, "第一稿", true));
        executor.runOnce();
        String current = topic.versionId();
        for (int round = 2; round <= 6; round++) {
            var parent = cases.detail(OWNER, topic.topicId(), null);
            var next = cases.submit(OWNER, topic.topicId(), answer(current, "第" + round + "稿", parent.questions()));
            current = next.versionId();
            executor.runOnce();
        }
        assertEquals(5, jdbc.queryForObject("SELECT followup_count FROM case_topic WHERE id=?",
                Integer.class, Long.parseLong(topic.topicId())));
        assertEquals(5, jdbc.queryForObject("""
                SELECT COUNT(*) FROM case_check c JOIN case_version v ON v.id = c.version_id
                WHERE v.topic_id = ? AND c.kind='COMPLETENESS' AND JSON_LENGTH(c.questions_json) > 0
                """, Integer.class, Long.parseLong(topic.topicId())));
        assertTrue(cases.detail(OWNER, topic.topicId(), null).questions().isEmpty());
    }

    @Test
    void failedModelCallsRetryThenLeaveTheDraftPrivateAndPending() {
        model.content = text -> { throw new CaseCheckFailure("MODEL_TIMEOUT", "合成超时", true); };
        model.completeness = text -> { throw new CaseCheckFailure("MODEL_TIMEOUT", "合成超时", true); };
        var topic = cases.submit(OWNER, null, input(null, "模型失败样本", true));
        for (int attempt = 0; attempt < 3; attempt++) {
            jdbc.update("UPDATE domain_job SET run_after=UTC_TIMESTAMP(3) WHERE status='QUEUED'");
            executor.runOnce();
        }
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM domain_job WHERE business_key=? AND status='FAILED'", Integer.class,
                "case_version:" + topic.versionId()));
        var detail = cases.detail(OWNER, topic.topicId(), null);
        assertEquals("PENDING", detail.reviewVerdict());
        assertEquals("PRIVATE", detail.visibility());
        assertEquals("FAILED", reviews.completenessStatus(Long.parseLong(topic.versionId())));
    }

    @Test
    void appealOnlyOpensForAProcessedDecisionAndNeverPublishes() throws Exception {
        model.content = text -> new CaseCheckModel.Content(ContentVerdict.REJECT, "合成违规", List.of());
        var topic = cases.submit(OWNER, null, input(null, "被退回的合成样本", true));
        executor.runOnce();
        assertEquals("RETURNED", cases.detail(OWNER, topic.topicId(), null).visibility());

        var body = mapper.createObjectNode().put("versionId", topic.versionId()).put("reason", "合成申诉理由")
                .put("requestKey", KEY);
        var issue = appeals.submit(OWNER, topic.topicId(), body);
        assertEquals("OPEN", issue.status());
        assertEquals(topic.topicId(), issue.targetId());
        assertEquals(KEY, jdbc.queryForObject("SELECT request_key FROM command_receipt WHERE operation=?",
                String.class, "POST /cases/" + topic.topicId() + "/appeals"));
        assertEquals(issue, appeals.submit(OWNER, topic.topicId(), body.deepCopy()));
        assertThrows(ApiException.class, () -> appeals.submit(OWNER, topic.topicId(),
                body.deepCopy().put("requestKey", UUID.randomUUID().toString())));
        assertThrows(ApiException.class, () -> appeals.submit(OTHER, topic.topicId(), body.deepCopy()));
        assertEquals("RETURNED", cases.detail(OWNER, topic.topicId(), null).visibility());
    }
}
