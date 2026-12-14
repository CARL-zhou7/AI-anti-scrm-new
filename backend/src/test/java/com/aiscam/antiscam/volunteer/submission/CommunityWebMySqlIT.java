package com.aiscam.antiscam.volunteer.submission;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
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
import java.nio.charset.StandardCharsets;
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
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Web-level acceptance over the real Spring MVC stack, security filters, MySQL schema and workers' executors.
 * Synthetic accounts and a fixed review clock keep the 24h boundary deterministic; the two model boundaries are
 * replaced because no external model is called in an isolated test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "app.simulation.llm.provider=scripted", "app.simulation.tts.provider=silent",
        "app.security.session-cookie-secure=false", "app.v4.case-check.worker-enabled=false",
        "app.v4.community.worker-enabled=false", "app.v4.transcription.worker-enabled=false",
        "app.v4.case-check.retry-backoff-seconds=1", "app.v4.community.merge-backoff-seconds=0"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class CommunityWebMySqlIT {
    private static final String PASSWORD = "Synthetic!2026";
    private static final Instant BASE = Instant.parse("2026-02-01T00:00:00Z");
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
        CommunityConfig.ReviewClock webReviewClock() {
            return new CommunityConfig.ReviewClock(CLOCK);
        }

        @Bean
        CommunityAdmissionScanner webAdmissionScanner(com.aiscam.antiscam.community.CommunityRepository community,
                                                      com.aiscam.antiscam.community.CommunityAdmissionService admission) {
            return new CommunityAdmissionScanner(community, admission, 100);
        }

        @Bean
        ReviewExpiryScanner webExpiryScanner(ReviewService reviews) {
            return new ReviewExpiryScanner(reviews, 50);
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired CaseCheckExecutor checkExecutor;
    @Autowired ContributionMergeExecutor mergeExecutor;
    @Autowired CommunityAdmissionScanner admissionScanner;
    @Autowired ReviewExpiryScanner expiryScanner;

    @MockitoBean CaseCheckModel checkModel;
    @MockitoBean ContributionMergeModel mergeModel;

    private long ownerId;
    private long voterBId;
    private long voterCId;
    private long voterDId;
    private long outsiderId;

    @BeforeEach
    void seed() {
        CLOCK.set(BASE);
        jdbc.execute("SET FOREIGN_KEY_CHECKS=0");
        for (String table : new String[]{"review_decision", "review_vote", "review_item", "material_proposal",
                "community_contribution", "community_comment", "community_like", "community_case", "case_check",
                "case_evidence", "case_version", "case_topic", "voice_transcript", "admin_issue", "domain_job",
                "command_receipt", "audit_event", "volunteer_membership", "sys_user"}) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.execute("SET FOREIGN_KEY_CHECKS=1");
        ownerId = user("webowner", "USER");
        voterBId = user("webvoterB", "USER");
        voterCId = user("webvoterC", "USER");
        voterDId = user("webvoterD", "USER");
        outsiderId = user("weboutsider", "USER");
        for (long id : new long[]{ownerId, voterBId, voterCId, voterDId}) {
            jdbc.update("INSERT INTO volunteer_membership(user_id,status,row_version,changed_by,changed_at,"
                    + "created_at,updated_at) VALUES (?, 'ACTIVE', 1, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3),"
                    + " UTC_TIMESTAMP(3))", id, id);
        }
        when(checkModel.content(any(), any())).thenReturn(
                new CaseCheckModel.Content(ContentVerdict.PASS, "合成内容通过", List.of("S-1")));
        when(checkModel.completeness(any(), any(), anyList(), anyInt())).thenReturn(
                new CaseCheckModel.Completeness(4, List.of(), ""));
        when(mergeModel.merge(any())).thenAnswer(invocation -> {
            ContributionMergeModel.Input input = invocation.getArgument(0);
            List<CommunityViews.Source> evidence = input.evidence();
            return List.of(
                    new ContributionMergeModel.Draft("FACT", "CASE", "amount",
                            "事实补充：" + input.contributionText(), evidence,
                            List.of(new CommunityViews.DiffView("案例正文", "原事实", "补充事实")), "补充事实",
                            List.of()),
                    new ContributionMergeModel.Draft("ADAPTATION", "CASE", "teaching",
                            "教学改编：让受害者主动核对对方身份。", evidence,
                            List.of(new CommunityViews.DiffView("教学环节", "原案例", "新增身份核对环节")),
                            "教学环节", List.of("WATCH", "REVERSE")));
        });
    }

    // ------------------------------------------------------------------ web acceptance

    @Test
    void communityAndFrozenReviewFlowPassesThroughTheRealWebStack() throws Exception {
        Session owner = login("webowner");
        JsonNode created = send(owner, HttpMethod.POST, "/anti.scam/v1/cases", submitBody(), 201);
        long topicId = Long.parseLong(created.path("topicId").asText());
        long versionId = Long.parseLong(created.path("versionId").asText());

        checkExecutor.runOnce();
        admissionScanner.runOnce();

        // admission is only the current eligible redacted revision; the owner still sees the private draft
        JsonNode detail = get(owner, "/anti.scam/v1/community/cases/" + topicId, 200);
        assertFalse(detail.path("text").asText().contains("13812345678"), "社区文本必须脱敏");
        assertTrue(detail.path("text").asText().contains("138****5678"));
        assertFalse(detail.path("sources").get(0).path("quote").asText().contains("6222020200112233445"));
        JsonNode privateDetail = get(owner, "/anti.scam/v1/cases/" + topicId, 200);
        assertEquals("PRIVATE", privateDetail.path("visibility").asText());
        assertTrue(privateDetail.path("text").asText().contains("13812345678"));

        Session voterB = login("webvoterB");
        JsonNode communityList = get(voterB, "/anti.scam/v1/community/cases", 200);
        assertTrue(hasTopic(communityList.path("items"), topicId), "社区列表只能包含已准入案例");
        assertFalse(hasTopic(get(owner, "/anti.scam/v1/community/cases", 200).path("items"), 999999));

        // comments and likes are idempotent web actions; plain comments never create merge jobs
        JsonNode comment = send(voterB, HttpMethod.POST, "/anti.scam/v1/cases/" + topicId + "/comments",
                Map.of("text", "我也遇到过类似话术，对方先让做小额任务。"), 201);
        assertEquals(0, count("SELECT COUNT(*) FROM domain_job WHERE kind='COMMUNITY_MERGE'"));
        assertEquals(0, count("SELECT COUNT(*) FROM community_like WHERE topic_id=?", topicId));
        send(voterB, HttpMethod.PUT, "/anti.scam/v1/cases/" + topicId + "/like", Map.of(), 200);
        JsonNode liked = send(voterB, HttpMethod.PUT, "/anti.scam/v1/cases/" + topicId + "/like", Map.of(), 200);
        assertTrue(liked.path("active").asBoolean());
        assertEquals(1, count("SELECT COUNT(*) FROM community_like WHERE topic_id=?", topicId));
        JsonNode unliked = send(voterB, HttpMethod.DELETE, "/anti.scam/v1/cases/" + topicId + "/like", null, 200);
        assertFalse(unliked.path("active").asBoolean());

        // explicit contribution: only the author's own same-case comment may be forwarded; requestKey replay wins
        String sourceId = detail.path("sources").get(0).path("id").asText();
        String requestKey = UUID.randomUUID().toString();
        Map<String, Object> contributionBody = Map.of("baseVersionId", Long.toString(versionId),
                "text", "补充事实：对方后来改用境外聊天软件继续联系。", "sourceRefs", List.of(sourceId),
                "requestKey", requestKey);
        JsonNode contribution = send(voterB, HttpMethod.POST,
                "/anti.scam/v1/cases/" + topicId + "/contributions", contributionBody, 202);
        long contributionId = Long.parseLong(contribution.path("contributionId").asText());
        JsonNode replay = send(voterB, HttpMethod.POST, "/anti.scam/v1/cases/" + topicId + "/contributions",
                contributionBody, 202);
        assertEquals(contributionId, Long.parseLong(replay.path("contributionId").asText()), "同键重放复用任务");
        assertEquals(1, count("SELECT COUNT(*) FROM community_contribution WHERE topic_id=?", topicId));
        send(voterB, HttpMethod.POST, "/anti.scam/v1/cases/" + topicId + "/contributions",
                Map.of("baseVersionId", Long.toString(versionId), "text", "换一个请求键但内容不同。",
                        "sourceRefs", List.of(sourceId), "requestKey", UUID.randomUUID().toString()), 202);
        mergeExecutor.runOnce();

        JsonNode reviews = get(voterB, "/anti.scam/v1/cases/" + topicId + "/reviews", 200);
        long factReview = openReview(reviews.path("items"), "FACT");
        long adaptationReview = openReview(reviews.path("items"), "ADAPTATION");
        assertTrue(factReview > 0 && adaptationReview > 0);
        Map<String, Object> voteBody = Map.of("frozenHash", frozenHash(factReview), "position", "FOR");
        assertEquals("OPEN", send(voterB, HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote",
                voteBody, 200).path("status").asText());
        Session voterC = login("webvoterC");
        send(voterC, HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote", voteBody, 200);
        // frozen object changed => VERSION_CONFLICT instead of a vote
        send(voterC, HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote",
                Map.of("frozenHash", "0".repeat(64), "position", "FOR"), 409);
        // insufficient voters keep the object open past the window
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals(0, expiryScanner.runOnce());
        Session voterD = login("webvoterD");
        JsonNode settled = send(voterD, HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote",
                voteBody, 200);
        assertEquals("PASSED", settled.path("status").asText());
        assertEquals(3, settled.path("forCount").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM review_decision WHERE review_id=?", factReview));
        assertEquals("OPEN", get(voterD, "/anti.scam/v1/reviews/" + adaptationReview, 200)
                .path("status").asText(), "尚未投票且人数不足的改编对象保持开放");

        // private data, missing CSRF and non-volunteer accounts are rejected by the web layer
        Session outsider = login("weboutsider");
        get(outsider, "/anti.scam/v1/community/cases", 403);
        MvcResult rejectedByCsrf = mockMvc.perform(request(HttpMethod.POST,
                        "/anti.scam/v1/cases/" + topicId + "/comments")
                        .session(outsider.http).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"无令牌\"}"))
                .andReturn();
        assertEquals(403, rejectedByCsrf.getResponse().getStatus(), "缺少 CSRF 令牌的写请求必须被拒绝");
        assertTrue(contributionId > 0);
    }

    @Test
    void threeOfFourFailsAndLateChangeIsRejected() throws Exception {
        Session owner = login("webowner");
        long topicId = admit(owner, "第二个合成案例：对方以假投资平台要求先交手续费。", "来源：群聊记录。");
        JsonNode reviews = get(owner, "/anti.scam/v1/cases/" + topicId + "/reviews", 200);
        long factReview = openReview(reviews.path("items"), "FACT");
        Map<String, Object> forVote = Map.of("frozenHash", frozenHash(factReview), "position", "FOR");
        Map<String, Object> against = Map.of("frozenHash", frozenHash(factReview), "position", "AGAINST");
        send(login("webvoterB"), HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote", forVote, 200);
        send(login("webvoterC"), HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote", forVote, 200);
        send(login("webvoterD"), HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote", forVote, 200);
        send(owner, HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote", against, 200);
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals(1, expiryScanner.runOnce());
        JsonNode rejected = get(owner, "/anti.scam/v1/reviews/" + factReview, 200);
        assertEquals("REJECTED", rejected.path("status").asText(), "3/4 赞成 = 75%，不得通过");
        assertEquals(3, rejected.path("forCount").asInt());
        assertEquals(1, rejected.path("againstCount").asInt());
        send(owner, HttpMethod.PUT, "/anti.scam/v1/reviews/" + factReview + "/vote", forVote, 409);
    }

    @Test
    void unsafeOrUncheckedSubmissionNeverReachesCommunity() throws Exception {
        Session owner = login("webowner");
        // identifying detail: the redaction policy is not sure, so the revision stays private with an audit trail
        JsonNode unsafe = send(owner, HttpMethod.POST, "/anti.scam/v1/cases", Map.of(
                "requestKey", UUID.randomUUID().toString(), "category", "TASK_REBATE",
                "text", "我叫张三，住在幸福小区3号楼，工作单位是某某公司，微信号 zhangsan123。",
                "sources", List.of(Map.of("type", "TESTIMONY", "locator", "合成来源", "quote", "无"))), 201);
        long unsafeTopic = Long.parseLong(unsafe.path("topicId").asText());
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        MvcResult hidden = mockMvc.perform(request(HttpMethod.GET,
                        "/anti.scam/v1/community/cases/" + unsafeTopic).session(owner.http)).andReturn();
        assertEquals(404, hidden.getResponse().getStatus(), "未通过脱敏/检查的修订不得出现在社区");
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='COMMUNITY_ADMISSION_BLOCKED'"));
        assertFalse(hasTopic(get(owner, "/anti.scam/v1/community/cases", 200).path("items"), unsafeTopic));
    }

    @Test
    void communityFeedOmitsPendingAndRestrictedCases() throws Exception {
        Session owner = login("webowner");
        long visible = admit(owner, "合成案例：有人用返利承诺诱导转账。", "合成来源：对方承诺返利。");
        long restricted = admit(owner, "合成案例：对方要求继续转账。", "合成来源：对方要求付款。");
        long pending = Long.parseLong(send(owner, HttpMethod.POST, "/anti.scam/v1/cases", submitBody(), 201)
                .path("topicId").asText());
        assertEquals(1, jdbc.update("UPDATE community_case SET status = 'RESTRICTED' WHERE topic_id = ?", restricted));

        JsonNode items = get(owner, "/anti.scam/v1/community/cases", 200).path("items");
        assertTrue(hasTopic(items, visible));
        assertFalse(hasTopic(items, pending));
        assertFalse(hasTopic(items, restricted));
        get(owner, "/anti.scam/v1/community/cases/" + pending, 404);
        get(owner, "/anti.scam/v1/community/cases/" + restricted, 404);
    }

    // ------------------------------------------------------------------ helpers

    private long admit(Session owner, String text, String quote) throws Exception {
        JsonNode created = send(owner, HttpMethod.POST, "/anti.scam/v1/cases", submitBody(text, quote), 201);
        long topicId = Long.parseLong(created.path("topicId").asText());
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        return topicId;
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

    private Session login(String username) throws Exception {
        Session session = new Session();
        JsonNode account = send(session, HttpMethod.POST, "/anti.scam/v1/auth/login",
                Map.of("username", username, "password", PASSWORD), 200);
        assertEquals(username, account.path("username").asText());
        return session;
    }

    private JsonNode get(Session session, String path, int expected) throws Exception {
        return perform(session, HttpMethod.GET, path, null, expected);
    }

    private JsonNode send(Session session, HttpMethod method, String path, Object body, int expected)
            throws Exception {
        return perform(session, method, path, body, expected);
    }

    private JsonNode perform(Session session, HttpMethod method, String path, Object body, int expected)
            throws Exception {
        var builder = request(method, path).session(session.http).with(csrf());
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(body));
        }
        MvcResult result = mockMvc.perform(builder).andReturn();
        int status = result.getResponse().getStatus();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(expected, status, method + " " + path + " -> " + content);
        return content.isBlank() ? mapper.createObjectNode() : mapper.readTree(content).path("data");
    }

    private boolean hasTopic(JsonNode items, long topicId) {
        for (JsonNode item : items) {
            if (item.path("topicId").asText().equals(Long.toString(topicId))) return true;
        }
        return false;
    }

    private long openReview(JsonNode items, String kind) {
        for (JsonNode item : items) {
            if (kind.equals(item.path("kind").asText()) && "OPEN".equals(item.path("status").asText())) {
                return Long.parseLong(item.path("reviewId").asText());
            }
        }
        return -1;
    }

    private String frozenHash(long reviewId) {
        return jdbc.queryForObject("SELECT frozen_hash FROM review_item WHERE id=?", String.class, reviewId);
    }

    private long user(String username, String role) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(
                    "INSERT INTO sys_user(username,password_hash,role) VALUES (?,?,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, username);
            ps.setString(2, passwords.encode(PASSWORD));
            ps.setString(3, role);
            return ps;
        }, key);
        long id = key.getKey().longValue();
        jdbc.queryForObject("SELECT id FROM sys_user WHERE id=?", Long.class, id);
        return id;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static final class Session {
        final MockHttpSession http = new MockHttpSession();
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
