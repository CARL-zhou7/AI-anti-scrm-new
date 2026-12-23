package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.agent.LlmClient;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.MembershipService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@DataJpaTest(showSql = false, properties = {"MYSQL_APP_PASSWORD=test-only",
        "app.content.voice-store=target/test-voice"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({SubmissionService.class, SubmissionAccess.class, SubmissionRepository.class, CaseReviewService.class,
        CaseReviewRepository.class, DomainJobRepository.class, VoiceTranscriptService.class,
        VoiceTranscriptRepository.class, VoiceAudioStore.class, MembershipService.class,
        JacksonAutoConfiguration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SubmissionMySqlIT {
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
        Flyway.configure().dataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword())
                .target("62").load().migrate();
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
    @Autowired MembershipService membership;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired Flyway flyway;
    @Autowired ObjectMapper mapper;
    @MockitoBean LlmClient llm;


    @Test
    void blankDatabaseMigratesAndValidates() {
        try (var blank = isolated()) {
            blank.start();
            var migration = Flyway.configure().dataSource(blank.getJdbcUrl(), blank.getUsername(), blank.getPassword()).load();
            migration.migrate();
            migration.validate();
            assertEquals(0, migration.info().pending().length);
        }
    }

    private ObjectNode input(String base) {
        var body = mapper.createObjectNode().put("requestKey", UUID.randomUUID().toString()).put("text", "合成样本");
        body.putArray("sources").addObject().put("type", "TESTIMONY").put("quote", "样本摘录").put("locator", "甲");
        if (base == null) body.put("category", "TASK_REBATE");
        else body.put("baseVersionId", base).putArray("answers");
        return body;
    }

    @Test
    void upgradeRaceOwnershipReplayAndAtomicity() throws Exception {
        flyway.validate();
        assertEquals(0, flyway.info().pending().length);
        assertEquals("ACTIVE", membership.current(7).status());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM volunteer_membership WHERE row_version=1", Integer.class));
        var initial = input(null).put("reportedAmountYuan", 4294967295L);
        assertEquals(List.of("OK", "OK"), race(null, initial, initial.deepCopy()));
        var first = cases.submit(OWNER, null, initial);
        String id = first.topicId();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM case_version", Integer.class));
        assertEquals("IDEMPOTENCY_CONFLICT", assertThrows(ApiException.class,
                () -> cases.submit(OWNER, null, initial.deepCopy().put("text", "其他样本"))).code);
        assertEquals(404, assertThrows(ApiException.class, () -> cases.detail(OTHER, id, null)).status);
        assertEquals(404, assertThrows(ApiException.class, () -> cases.submit(OTHER, id, input(first.versionId()))).status);
        assertTrue(cases.list(OTHER, "SUBMISSION", null, 20).items().isEmpty());
        assertEquals(List.of("OK", "VERSION_CONFLICT"), race(id, input(first.versionId()), input(first.versionId())));
        var next = cases.detail(OWNER, id, null);
        assertEquals(4294967295L, next.reportedAmountYuan());
        assertEquals("PRIVATE", next.visibility());
        assertEquals("PENDING", next.reviewVerdict());
        assertEquals("样本摘录", next.sources().getFirst().quote());
        var clear = input(next.versionId()).putNull("reportedAmountYuan");
        var cleared = cases.submit(OWNER, id, clear);
        assertNull(cleared.reportedAmountYuan());
        var zero = cases.submit(OWNER, id, input(cleared.versionId()).put("reportedAmountYuan", 0));
        assertEquals(0L, zero.reportedAmountYuan());
        assertEquals(cleared, cases.submit(OWNER, id, clear));
        assertEquals(first, cases.submit(OWNER, null, initial));
        assertEquals(4294967295L, cases.detail(OWNER, id, first.versionId()).reportedAmountYuan());
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM case_evidence WHERE owner_id=7", Integer.class));
        assertEquals(8, jdbc.queryForObject("SELECT COUNT(*) FROM domain_job WHERE status='QUEUED' AND attempts=0", Integer.class));

        transactions.executeWithoutResult(tx -> {
            cases.submit(OWNER, id, input(zero.versionId()));
            tx.setRollbackOnly();
        });
        assertEquals(zero.versionId(), cases.detail(OWNER, id, null).versionId());
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM case_version", Integer.class));
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM command_receipt", Integer.class));
        assertEquals(8, jdbc.queryForObject("SELECT COUNT(*) FROM domain_job", Integer.class));
        var second = cases.submit(OWNER, null, input(null));
        assertEquals(404, assertThrows(ApiException.class, () -> cases.detail(OWNER, id, second.versionId())).status);
        var page = cases.list(OWNER, "SUBMISSION", null, 1);
        assertEquals(second.topicId(), page.items().getFirst().targetId());
        assertEquals(id, cases.list(OWNER, "SUBMISSION", page.nextCursor(), 1).items().getFirst().targetId());
        assertEquals("INVALID_CURSOR", assertThrows(ApiException.class,
                () -> cases.list(OTHER, "SUBMISSION", page.nextCursor(), 1)).code);
        membership.change(9, 7, new MembershipService.Change("SUSPENDED", "合成测试", "1"), "fixture");
        assertEquals(403, assertThrows(ApiException.class, () -> cases.submit(OWNER, null, initial)).status);
        assertEquals(403, assertThrows(ApiException.class, () -> cases.submit(OWNER, id, clear)).status);
        assertEquals(zero.versionId(), cases.detail(OWNER, id, null).versionId());
        assertEquals(2, cases.list(OWNER, "SUBMISSION", null, 20).items().size());
    }

    private List<String> race(String id, ObjectNode a, ObjectNode b) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = List.of(a, b).stream().map(body -> pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try { cases.submit(OWNER, id, body); return "OK"; }
                catch (ApiException ex) { return ex.code; }
            })).toList();
            return List.of(results.getFirst().get(15, TimeUnit.SECONDS), results.getLast().get(15, TimeUnit.SECONDS))
                    .stream().sorted().toList();
        }
    }
}
