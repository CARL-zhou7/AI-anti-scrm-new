package com.aiscam.antiscam.volunteer.submission;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

import com.aiscam.antiscam.community.CommunityAdmissionScanner;
import com.aiscam.antiscam.community.CommunityConfig;
import com.aiscam.antiscam.community.CommunityViews;
import com.aiscam.antiscam.community.ContributionMergeExecutor;
import com.aiscam.antiscam.community.ContributionMergeModel;
import com.aiscam.antiscam.community.ReviewExpiryScanner;
import com.aiscam.antiscam.community.ReviewService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real HTTP acceptance: a random-port Tomcat serves the actual REST contract; each synthetic account keeps its own
 * cookie jar and CSRF token, exactly like the browser client. The external model boundary is replaced by a fake.
 */
@Testcontainers // Keep MySQL alive until the Spring context closes.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.simulation.llm.provider=scripted", "app.simulation.tts.provider=silent",
        "app.security.session-cookie-secure=false", "app.v4.case-check.worker-enabled=false",
        "app.v4.community.worker-enabled=false", "app.v4.transcription.worker-enabled=false",
        "app.v4.case-check.retry-backoff-seconds=1", "app.v4.community.merge-backoff-seconds=0"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CommunityHttpMySqlIT {
    private static final String PASSWORD = "Synthetic!2026";
    private static final Instant BASE = Instant.parse("2026-03-01T00:00:00Z");
    private static final MutableClock CLOCK = new MutableClock(BASE);

    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.45")
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_bin")
            .withUrlParam("connectionTimeZone", "UTC")
            .withUrlParam("forceConnectionTimeZoneToSession", "true");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        @Primary
        CommunityConfig.ReviewClock httpReviewClock() {
            return new CommunityConfig.ReviewClock(CLOCK);
        }

        @Bean
        CommunityAdmissionScanner httpAdmissionScanner(com.aiscam.antiscam.community.CommunityRepository community,
                                                       com.aiscam.antiscam.community.CommunityAdmissionService admission) {
            return new CommunityAdmissionScanner(community, admission, 100);
        }

        @Bean
        ReviewExpiryScanner httpExpiryScanner(ReviewService reviews) {
            return new ReviewExpiryScanner(reviews, 50);
        }
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired CaseCheckExecutor checkExecutor;
    @Autowired ContributionMergeExecutor mergeExecutor;
    @Autowired CommunityAdmissionScanner admissionScanner;
    @Autowired ReviewExpiryScanner expiryScanner;

    @MockitoBean CaseCheckModel checkModel;
    @MockitoBean ContributionMergeModel mergeModel;

    @BeforeEach
    void seed() {
        CLOCK.set(BASE);
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("SET FOREIGN_KEY_CHECKS=0");
                try {
                    for (String table : new String[]{"community_review_notice", "community_case_publication",
                            "community_review_context", "community_proposal_relation", "proposal_contribution",
                            "community_review_binding", "community_contribution_context", "community_revision",
                            "community_branch", "community_contribution_assessment", "review_decision", "review_vote",
                            "review_item", "material_proposal", "community_contribution", "community_comment",
                            "community_like", "community_case", "case_check", "case_evidence", "case_version",
                            "case_topic", "voice_transcript", "admin_issue", "domain_job", "command_receipt",
                            "audit_event", "volunteer_membership", "sys_user"}) {
                        statement.executeUpdate("DELETE FROM " + table);
                    }
                } finally {
                    statement.execute("SET FOREIGN_KEY_CHECKS=1");
                }
            }
            return null;
        });
        for (String username : new String[]{"httpowner", "httpvoterB", "httpvoterC", "httpvoterD"}) {
            long id = user(username, "USER");
            jdbc.update("INSERT INTO volunteer_membership(user_id,status,row_version,changed_by,changed_at,"
                    + "created_at,updated_at) VALUES (?, 'ACTIVE', 1, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3),"
                    + " UTC_TIMESTAMP(3))", id, id);
        }
        user("httpoutsider", "USER");
        when(checkModel.content(any(), any())).thenReturn(
                new CaseCheckModel.Content(ContentVerdict.PASS, "合成内容通过", List.of("S-1")));
        when(checkModel.completeness(any(), any(), anyList(), anyInt())).thenReturn(
                new CaseCheckModel.Completeness(4, List.of(), ""));
        when(mergeModel.merge(any())).thenAnswer(invocation -> {
            ContributionMergeModel.Input input = invocation.getArgument(0);
            return List.of(
                    new ContributionMergeModel.Draft("FACT", "CASE", "amount",
                            "事实补充：" + input.contributionText(), input.evidence(),
                            List.of(new CommunityViews.DiffView("案例正文", "原事实", "补充事实")), "补充事实",
                            List.of()),
                    new ContributionMergeModel.Draft("ADAPTATION", "CASE", "teaching",
                            "教学改编：让受害者主动核对对方身份。", input.evidence(),
                            List.of(new CommunityViews.DiffView("教学环节", "原案例", "新增身份核对环节")),
                            "教学环节", List.of("WATCH", "REVERSE")));
        });
    }

    @Test
    void realHttpJourneyAdmitsRedactedCaseAndSettlesFrozenReviews() throws Exception {
        Session owner = login("httpowner");
        JsonNode created = owner.send("POST", "/cases", submitBody(), 201);
        long topicId = Long.parseLong(created.path("topicId").asText());
        long versionId = Long.parseLong(created.path("versionId").asText());
        checkExecutor.runOnce();
        admissionScanner.runOnce();

        JsonNode community = owner.get("/community/cases/" + topicId, 200);
        assertTrue(community.path("text").asText().contains("138****5678"));
        assertFalse(community.path("text").asText().contains("13812345678"));
        assertEquals("PRIVATE", owner.get("/cases/" + topicId, 200).path("visibility").asText());

        Session voterB = login("httpvoterB");
        assertTrue(containsTopic(voterB.get("/community/cases", 200).path("items"), topicId));

        voterB.send("POST", "/cases/" + topicId + "/comments", Map.of("text", "我也遇到过这种话术。"), 201);
        assertEquals(0, count("SELECT COUNT(*) FROM domain_job WHERE kind='COMMUNITY_MERGE'"));
        voterB.send("PUT", "/cases/" + topicId + "/like", Map.of(), 200);
        JsonNode liked = voterB.send("PUT", "/cases/" + topicId + "/like", Map.of(), 200);
        assertTrue(liked.path("active").asBoolean());
        assertEquals(1, count("SELECT COUNT(*) FROM community_like WHERE topic_id=?", topicId));
        assertFalse(voterB.send("DELETE", "/cases/" + topicId + "/like", null, 200)
                .path("active").asBoolean());

        Session voterC = login("httpvoterC");
        Session voterD = login("httpvoterD");
        String reviewsPath = "/cases/" + topicId + "/reviews";
        long initialReview = openReview(owner.get(reviewsPath, 200).path("items"), "FACT", "INITIAL");
        Map<String, Object> initialVote = Map.of("frozenHash", frozenHash(initialReview), "position", "FOR");
        for (Session voter : List.of(voterB, voterC, voterD)) {
            voter.send("PUT", "/reviews/" + initialReview + "/vote", initialVote, 200);
        }
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals(1, expiryScanner.runOnce());
        JsonNode initial = owner.get("/reviews/" + initialReview, 200);
        assertEquals("PASSED", initial.path("status").asText());
        assertEquals("APPLIED", initial.path("applicationStatus").asText());

        String sourceId = community.path("sources").get(0).path("id").asText();
        Map<String, Object> contribution = Map.of("baseVersionId", Long.toString(versionId),
                "branchId", initial.path("branchId").asText(), "baseRevisionId", initial.path("resultRevisionId").asText(),
                "intent", "AMEND",
                "text", "补充事实：对方改用境外聊天软件继续联系。", "sourceRefs", List.of(sourceId),
                "requestKey", UUID.randomUUID().toString());
        long contributionId = Long.parseLong(voterB.send("POST",
                "/cases/" + topicId + "/contributions", contribution, 202).path("contributionId").asText());
        assertEquals(contributionId, Long.parseLong(voterB.send("POST",
                "/cases/" + topicId + "/contributions", contribution, 202).path("contributionId").asText()));
        assertEquals(1, count("SELECT COUNT(*) FROM community_contribution WHERE topic_id=?", topicId));
        assertEquals(1, mergeExecutor.runOnce());
        JsonNode merged = voterB.get("/contributions/" + contributionId, 200);
        assertEquals("SUCCEEDED", merged.path("status").asText(), merged::toString);

        JsonNode reviews = voterB.get(reviewsPath, 200).path("items");
        long factReview = openReview(reviews, "FACT", "AMEND");
        long adaptationReview = openReview(reviews, "ADAPTATION", "AMEND");
        Map<String, Object> voteBody = Map.of("frozenHash", frozenHash(factReview), "position", "FOR");
        assertEquals("OPEN", voterB.send("PUT", "/reviews/" + factReview + "/vote", voteBody, 200)
                .path("status").asText());
        voterC.send("PUT", "/reviews/" + factReview + "/vote", voteBody, 200);
        voterC.send("PUT", "/reviews/" + factReview + "/vote",
                Map.of("frozenHash", "0".repeat(64), "position", "FOR"), 409);
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals(0, expiryScanner.runOnce());
        JsonNode settled = voterD.send("PUT", "/reviews/" + factReview + "/vote", voteBody, 200);
        assertEquals("PASSED", settled.path("status").asText());
        assertEquals("APPLIED", settled.path("applicationStatus").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM review_decision WHERE review_id=?", factReview));
        assertEquals("OPEN", voterB.get("/reviews/" + adaptationReview, 200).path("status").asText());

        Session outsider = login("httpoutsider");
        outsider.get("/community/cases", 403);
        HttpResponse<String> withoutCsrf = outsider.raw("POST", "/cases/" + topicId + "/comments",
                "{\"text\":\"无令牌\"}", null);
        assertEquals(403, withoutCsrf.statusCode(), "缺少 CSRF 令牌的真实 HTTP 写请求必须被拒绝");
    }

    @Test
    void realHttpThresholdsRejectThreeOfFourAndLateChanges() throws Exception {
        Session owner = login("httpowner");
        JsonNode created = owner.send("POST", "/cases", submitBody(
                "合成案例：对方以假投资平台要求先交手续费。", "来源：合成聊天记录。"), 201);
        long topicId = Long.parseLong(created.path("topicId").asText());
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        JsonNode reviews = owner.get("/cases/" + topicId + "/reviews", 200).path("items");
        long factReview = openReview(reviews, "FACT", "INITIAL");
        Map<String, Object> forVote = Map.of("frozenHash", frozenHash(factReview), "position", "FOR");
        Map<String, Object> against = Map.of("frozenHash", frozenHash(factReview), "position", "AGAINST");
        login("httpvoterB").send("PUT", "/reviews/" + factReview + "/vote", forVote, 200);
        login("httpvoterC").send("PUT", "/reviews/" + factReview + "/vote", forVote, 200);
        login("httpvoterD").send("PUT", "/reviews/" + factReview + "/vote", forVote, 200);
        owner.send("PUT", "/reviews/" + factReview + "/vote", against, 200);
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals(1, expiryScanner.runOnce());
        JsonNode rejected = owner.get("/reviews/" + factReview, 200);
        assertEquals("REJECTED", rejected.path("status").asText(), "3/4 赞成 = 75%，不得通过");
        assertEquals(3, rejected.path("forCount").asInt());
        assertEquals(1, rejected.path("againstCount").asInt());
        owner.send("PUT", "/reviews/" + factReview + "/vote", forVote, 409);
    }

    // ------------------------------------------------------------------ HTTP client

    private Session login(String username) throws Exception {
        Session session = new Session();
        session.refreshCsrf();
        JsonNode account = session.send("POST", "/auth/login",
                Map.of("username", username, "password", PASSWORD), 200);
        assertEquals(username, account.path("username").asText());
        session.refreshCsrf();
        return session;
    }

    private ObjectNode submitBody() {
        return submitBody("合成案例：对方以刷单返利为由要求转账到 13812345678，并发送了收款账号。",
                "收款账号 6222020200112233445，对方昵称任务专员。");
    }

    private ObjectNode submitBody(String text, String quote) {
        ObjectNode body = mapper.createObjectNode().put("requestKey", UUID.randomUUID().toString())
                .put("category", "TASK_REBATE").put("text", text);
        body.putArray("sources").addObject().put("type", "TESTIMONY").put("locator", "合成来源")
                .put("quote", quote);
        return body;
    }

    private final class Session {
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(10)).build();
        String token;
        String header = "X-CSRF-TOKEN";

        void refreshCsrf() throws Exception {
            JsonNode data = mapper.readTree(raw("GET", "/auth/csrf", null, token).body()).path("data");
            token = data.path("token").asText();
            if (!data.path("headerName").asText().isBlank()) header = data.path("headerName").asText();
        }

        JsonNode get(String path, int expected) throws Exception {
            return exchange("GET", path, null, expected);
        }

        JsonNode send(String method, String path, Object body, int expected) throws Exception {
            return exchange(method, path, body, expected);
        }

        private JsonNode exchange(String method, String path, Object body, int expected) throws Exception {
            HttpResponse<String> response = raw(method, path,
                    body == null ? null : mapper.writeValueAsString(body), token);
            assertEquals(expected, response.statusCode(), method + " " + path + " -> " + response.body());
            String content = response.body();
            return content == null || content.isBlank() ? mapper.createObjectNode()
                    : mapper.readTree(content).path("data");
        }

        /** Sends exactly one request; a null CSRF value keeps the request free of the write header. */
        HttpResponse<String> raw(String method, String path, String body, String csrf) throws Exception {
            HttpRequest.Builder builder = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/anti.scam/v1" + path))
                    .timeout(Duration.ofSeconds(20)).header("Accept", "application/json");
            if (csrf != null) builder.header(header, csrf);
            if (body != null) builder.header("Content-Type", "application/json");
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    private boolean containsTopic(JsonNode items, long topicId) {
        for (JsonNode item : items) {
            if (item.path("topicId").asText().equals(Long.toString(topicId))) return true;
        }
        return false;
    }

    private long openReview(JsonNode items, String kind, String action) {
        for (JsonNode item : items) {
            if (kind.equals(item.path("kind").asText()) && action.equals(item.path("action").asText())
                    && "OPEN".equals(item.path("status").asText())) {
                return Long.parseLong(item.path("reviewId").asText());
            }
        }
        throw new AssertionError("Missing open " + action + " review of kind " + kind);
    }

    private String frozenHash(long reviewId) {
        return jdbc.queryForObject("SELECT frozen_hash FROM review_item WHERE id=?", String.class, reviewId);
    }

    private long user(String username, String role) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(
                    "INSERT INTO sys_user(username,password_hash,role) VALUES (?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, username);
            ps.setString(2, passwords.encode(PASSWORD));
            ps.setString(3, role);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    static final class MutableClock extends Clock {
        private volatile Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant value) {
            this.instant = value;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override public Instant instant() {
            return instant;
        }
    }
}
