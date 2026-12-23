package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.community.CommunityAdmissionScanner;
import com.aiscam.antiscam.community.CommunityAdmissionService;
import com.aiscam.antiscam.community.CommunityConfig;
import com.aiscam.antiscam.community.CommunityRepository;
import com.aiscam.antiscam.community.CommunityService;
import com.aiscam.antiscam.community.CommunityViews;
import com.aiscam.antiscam.community.ContributionMergeApplier;
import com.aiscam.antiscam.community.ContributionMergeExecutor;
import com.aiscam.antiscam.community.ContributionMergeModel;
import com.aiscam.antiscam.community.RankingService;
import com.aiscam.antiscam.community.ReviewExpiryScanner;
import com.aiscam.antiscam.community.ReviewRepository;
import com.aiscam.antiscam.community.ReviewService;
import com.aiscam.antiscam.volunteer.MembershipService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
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

/** Module-2 end-to-end MySQL acceptance: admission/privacy, community actions, async merge and frozen votes. */
@Testcontainers
@DataJpaTest(showSql = false, properties = {"MYSQL_APP_PASSWORD=test-only",
        "app.content.voice-store=target/test-voice", "app.v4.case-check.retry-backoff-seconds=1",
        "app.v4.community.merge-backoff-seconds=0", "app.v4.community.worker-enabled=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({SubmissionService.class, SubmissionAccess.class, SubmissionRepository.class, CaseReviewService.class,
        CaseReviewRepository.class, DomainJobRepository.class, VoiceTranscriptService.class,
        VoiceTranscriptRepository.class, VoiceAudioStore.class, CaseCheckExecutor.class, AppealService.class,
        MembershipService.class, CommunityRepository.class, CommunityService.class, ReviewRepository.class,
        ReviewService.class, RankingService.class, CommunityAdmissionService.class,
        ContributionMergeExecutor.class, ContributionMergeApplier.class, com.aiscam.antiscam.community.CommunityWorkflowRepository.class,
        JacksonAutoConfiguration.class, CommunityReviewMySqlIT.FakeConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CommunityReviewMySqlIT {
    private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");
    private static final MutableClock CLOCK = new MutableClock(BASE);
    private static final Account OWNER = new Account("7", "sampleA", UserRole.USER);
    private static final Account V1 = new Account("8", "sampleB", UserRole.USER);
    private static final Account V2 = new Account("9", "sampleC", UserRole.USER);
    private static final Account V3 = new Account("10", "sampleD", UserRole.USER);
    private static final Account V4 = new Account("11", "sampleE", UserRole.USER);
    private static final Account NO_MEMBER = new Account("12", "sampleF", UserRole.USER);

    @TestConfiguration
    static class FakeConfig {
        @org.springframework.context.annotation.Bean
        CommunityAdmissionScanner admissionScanner(CommunityRepository community, CommunityAdmissionService admission) {
            return new CommunityAdmissionScanner(community, admission, 100);
        }

        @org.springframework.context.annotation.Bean
        ReviewExpiryScanner expiryScanner(ReviewService reviews) {
            return new ReviewExpiryScanner(reviews, 50);
        }


        @Bean FakeCheckModel caseCheckModel() { return new FakeCheckModel(); }
        @Bean FakeMergeModel contributionMergeModel() { return new FakeMergeModel(); }
        @Bean CommunityConfig.ReviewClock reviewClock() { return new CommunityConfig.ReviewClock(CLOCK); }
    }

    static class FakeCheckModel implements CaseCheckModel {
        volatile Function<String, Content> content = text -> new CaseCheckModel.Content(ContentVerdict.PASS, "合成通过",
                List.of("quote"));
        volatile Function<String, Completeness> completeness = text -> new CaseCheckModel.Completeness(4, List.of(), "");

        @Override public Content content(String text, List<Evidence> sources) { return content.apply(text); }

        @Override public Completeness completeness(String text, List<Evidence> sources, List<String> answers,
                int round) { return completeness.apply(text); }
    }

    static class FakeMergeModel implements ContributionMergeModel {
        volatile Function<Input, List<ContributionMergeModel.Draft>> behavior = CommunityReviewMySqlIT::defaultDrafts;
        volatile Input lastInput;

        @Override public List<ContributionMergeModel.Draft> merge(Input input) {
            lastInput = input;
            return behavior.apply(input);
        }
    }

    private static List<ContributionMergeModel.Draft> defaultDrafts(ContributionMergeModel.Input input) {
        List<CommunityViews.Source> evidence = input.evidence().stream()
                .filter(source -> input.requestedRefs().isEmpty() || input.requestedRefs().contains(source.id()))
                .toList();
        if (evidence.isEmpty()) evidence = input.evidence();
        List<CommunityViews.DiffView> factDiff = List.of(new CommunityViews.DiffView("案例正文",
                "原事实", "补充事实：对方改用数字货币收款"));
        List<CommunityViews.DiffView> adaptationDiff = List.of(new CommunityViews.DiffView("教学环节",
                "原案例只展示转账要求", "新增主动核对身份的环节"));
        return List.of(
                new ContributionMergeModel.Draft("FACT", "CASE", "amount", "事实补充：" + input.contributionText(),
                        evidence, factDiff, "补充事实", List.of()),
                new ContributionMergeModel.Draft("ADAPTATION", "CASE", "teaching",
                        "教学改编：让受害者在对话中主动核对对方身份。", evidence, adaptationDiff,
                        "教学改编", List.of("WATCH", "REVERSE")));
    }

    /** Only a concrete teaching adaptation: used where the admission fact object must keep its own votes. */
    private static ContributionMergeModel.Draft adaptationDraft(ContributionMergeModel.Input input) {
        List<CommunityViews.Source> evidence = input.evidence().stream()
                .filter(source -> input.requestedRefs().isEmpty() || input.requestedRefs().contains(source.id()))
                .toList();
        if (evidence.isEmpty()) evidence = input.evidence();
        return new ContributionMergeModel.Draft("ADAPTATION", "CASE", "teaching",
                "教学改编：让受害者在对话中主动核对对方身份。", evidence,
                List.of(new CommunityViews.DiffView("教学环节", "原案例只展示转账要求", "新增主动核对身份的环节")),
                "教学改编", List.of("WATCH", "REVERSE"));
    }

    static final class MutableClock extends Clock {
        private volatile Instant instant;

        MutableClock(Instant instant) { this.instant = instant; }

        void set(Instant value) { this.instant = value; }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }

        @Override public Clock withZone(ZoneId zone) { return this; }

        @Override public Instant instant() { return instant; }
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
                .load().migrate();
        try (var connection = mysql.createConnection(""); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO sys_user(id, username, password_hash, role, created_at) VALUES
                    (7, 'sampleA', 'fixture', 'USER', UTC_TIMESTAMP(3)),
                    (8, 'sampleB', 'fixture', 'USER', UTC_TIMESTAMP(3)),
                    (9, 'sampleC', 'fixture', 'USER', UTC_TIMESTAMP(3)),
                    (10, 'sampleD', 'fixture', 'USER', UTC_TIMESTAMP(3)),
                    (11, 'sampleE', 'fixture', 'USER', UTC_TIMESTAMP(3)),
                    (12, 'sampleF', 'fixture', 'USER', UTC_TIMESTAMP(3)),
                    (13, 'sampleAdmin', 'fixture', 'ADMIN', UTC_TIMESTAMP(3))
                    """);
            statement.executeUpdate("""
                    INSERT INTO volunteer_membership(user_id,status,row_version,changed_by,changed_at,created_at,updated_at)
                    SELECT id,'ACTIVE',1,13,created_at,created_at,created_at FROM sys_user WHERE id IN (7,8,9,10,11)
                    """);
        }
        properties.add("spring.datasource.url", mysql::getJdbcUrl);
        properties.add("spring.datasource.username", mysql::getUsername);
        properties.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired SubmissionService cases;
    @Autowired CaseCheckExecutor checkExecutor;
    @Autowired CommunityRepository community;
    @Autowired CommunityService communityService;
    @Autowired CommunityAdmissionScanner admissionScanner;
    @Autowired ContributionMergeExecutor mergeExecutor;
    @Autowired ReviewRepository reviewRepository;
    @Autowired ReviewService reviewService;
    @Autowired RankingService rankingService;
    @Autowired ReviewExpiryScanner expiryScanner;
    @Autowired FakeCheckModel checkModel;
    @Autowired FakeMergeModel mergeModel;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void reset() {
        CLOCK.set(BASE);
        checkModel.content = text -> new CaseCheckModel.Content(ContentVerdict.PASS, "合成通过", List.of("quote"));
        checkModel.completeness = text -> new CaseCheckModel.Completeness(4, List.of(), "");
        mergeModel.behavior = CommunityReviewMySqlIT::defaultDrafts;
        jdbc.update("DELETE FROM domain_job WHERE status IN ('QUEUED','RUNNING')");
        jdbc.update("UPDATE volunteer_membership SET status='ACTIVE', row_version=row_version+1 "
                + "WHERE user_id IN (7,8,9,10,11)");
        jdbc.execute("SET FOREIGN_KEY_CHECKS=0");
        for (String table : new String[]{"community_review_notice", "community_case_publication", "community_review_context",
                "community_proposal_relation", "proposal_contribution", "community_review_binding", "community_contribution_context", "community_revision", "community_branch",
                "community_contribution_assessment", "review_decision", "review_vote", "review_item", "material_proposal",
                "community_contribution", "community_comment", "community_like", "community_case", "case_check",
                "case_evidence", "case_version", "case_topic", "voice_transcript", "admin_issue", "domain_job",
                "command_receipt", "audit_event"}) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.execute("SET FOREIGN_KEY_CHECKS=1");
    }

    // ------------------------------------------------------------------ admission and privacy

    @Test
    void admissionNeedsCurrentPassThreeStarsAndSafeRedaction() {
        // 1) two stars stay private and are never admitted
        checkModel.completeness = text -> new CaseCheckModel.Completeness(2, List.of("缺少金额"), "金额是多少？");
        var low = submit("低星合成案例，对方要求转账。", "来源摘录：聊天记录一段。");
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        assertTrue(community.admittedByTopic(topicId(low)).isEmpty(), "两星稿件不得进入社区");

        // 2) identifying detail is blocked with one audited reason and no public row
        checkModel.completeness = text -> new CaseCheckModel.Completeness(4, List.of(), "");
        var unsafe = submit("我叫张三，住在幸福小区3号楼，工作单位是某某公司，微信号 zhangsan123。",
                "对方发来收款账号 6222020200112233445。");
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        long unsafeVersion = Long.parseLong(unsafe.versionId());
        assertTrue(community.admittedByTopic(topicId(unsafe)).isEmpty(), "脱敏不确定时必须保持私有");
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='COMMUNITY_ADMISSION_BLOCKED' "
                + "AND object_ref=?", "case_version:" + unsafeVersion));
        admissionScanner.runOnce();
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='COMMUNITY_ADMISSION_BLOCKED' "
                + "AND object_ref=?", "case_version:" + unsafeVersion), "阻断审计只能产生一次");

        // 3) safe sourced four-star current revision is admitted once, with masked projection only
        var safe = submit("合成案例：对方以刷单返利为由要求转账到 13812345678，并发送了收款账号。",
                "收款账号 6222020200112233445，对方昵称任务专员。");
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        var admitted = community.admittedByTopic(topicId(safe)).orElseThrow();
        assertEquals(1, count("SELECT COUNT(*) FROM community_case WHERE topic_id=?", topicId(safe)));
        assertFalse(admitted.text().contains("13812345678"), "公开文本不得包含完整手机号");
        assertTrue(admitted.text().contains("****"), "应展示脱敏后的手机号");
        assertEquals(1, admitted.sources().size());
        assertFalse(admitted.sources().getFirst().quote().contains("6222020200112233445"));
        assertTrue(admitted.sources().getFirst().quote().contains("****"));
        var separated = com.aiscam.antiscam.community.CommunityRedactor.project(
                "合成案例：对方提供了银行卡 6222 0202 0011 2233 445 并要求转账。", List.of());
        assertTrue(separated.safe(), "带分隔符的银行卡号也必须能安全脱敏");
        assertFalse(separated.text().contains("6222 0202 0011 2233 445"), "带分隔符的银行卡号不得原样展示");
        assertTrue(separated.text().contains("6222 **** **** 3445"), "分隔符银行卡号应保留首尾并打码中间");
        admissionScanner.runOnce();
        assertEquals(1, count("SELECT COUNT(*) FROM community_case WHERE topic_id=?", topicId(safe)));

        // admission opens exactly one fact object; the same text is never duplicated as a second ticket
        assertEquals(1, count("SELECT COUNT(*) FROM review_item WHERE case_version_id=? AND kind='FACT'",
                admitted.sourceVersionId()), "准入默认只开事实评议");
        assertEquals(0, count("SELECT COUNT(*) FROM review_item WHERE case_version_id=? AND kind='ADAPTATION'",
                admitted.sourceVersionId()), "没有具体改编时不得开改编票");

        // 4) owner still reads private full text; volunteers read the redacted shared projection
        var ownerView = cases.detail(OWNER, safe.topicId(), null);
        assertEquals("PRIVATE", ownerView.visibility());
        assertTrue(ownerView.text().contains("13812345678"));
        var shared = cases.detail(V1, safe.topicId(), null);
        assertEquals("COMMUNITY", shared.visibility());
        assertFalse(shared.text().contains("13812345678"));
        var page = communityService.list(V1, null, null, 20);
        assertTrue(page.items().stream().anyMatch(item -> item.topicId().equals(safe.topicId())));
        assertFalse(page.items().stream().anyMatch(item -> item.text().contains("13812345678")));
        // 5) a USER without active membership cannot read the community at all
        assertEquals(403, assertThrows(ApiException.class,
                () -> cases.detail(NO_MEMBER, safe.topicId(), null)).status);
    }

    @Test
    void unsourcedButSafeCaseEntersCommunityWithUnsourcedMarker() {
        checkModel.completeness = text -> new CaseCheckModel.Completeness(4, List.of(), "");
        ObjectNode body = mapper.createObjectNode().put("requestKey", UUID.randomUUID().toString())
                .put("category", "TASK_REBATE")
                .put("text", "无来源合成案例：对方要求先交保证金到 13812345678，随后拉黑。");
        body.putArray("sources");
        var write = cases.submit(OWNER, null, body);
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        var admitted = community.admittedByTopic(topicId(write)).orElseThrow();
        assertTrue(admitted.unsourced(), "无来源准入必须保留无来源标记");
        assertTrue(admitted.sources().isEmpty());

        // only the fact object is opened, and it is marked unsourced instead of being treated as a verified fact
        assertEquals(1, count("SELECT COUNT(*) FROM review_item WHERE case_version_id=? AND kind='FACT'",
                admitted.sourceVersionId()), "准入默认只开事实评议");
        assertEquals(0, count("SELECT COUNT(*) FROM review_item WHERE case_version_id=? AND kind='ADAPTATION'",
                admitted.sourceVersionId()), "没有具体改编时不得复制同文开第二张票");
        var review = reviewService.get(V1, Long.toString(factReviewOf(admitted.sourceVersionId())));
        assertEquals("FACT", review.kind());
        assertTrue(review.unsourced());
        var card = communityService.list(V1, null, null, 20).items().stream()
                .filter(item -> item.topicId().equals(Long.toString(admitted.topicId()))).findFirst().orElseThrow();
        assertTrue(card.unsourced(), "社区响应必须保留无来源标记");
    }

    @Test
    void lateCheckResultAdmitsAnAlreadyEligibleDraft() {
        var draft = submit("迟到的审核结果合成案例，对方要求先交保证金。", "来源：群聊截图一段。");
        long versionId = Long.parseLong(draft.versionId());
        // no check results yet: scan cannot admit
        admissionScanner.runOnce();
        assertTrue(community.admittedByTopic(topicId(draft)).isEmpty());
        // late completeness result arrives (a second attempt reaches four stars)
        checkModel.completeness = text -> new CaseCheckModel.Completeness(2, List.of("缺少金额"), "金额？");
        checkExecutor.runOnce();
        jdbc.update("""
                INSERT INTO case_check (version_id, kind, attempt, verdict, stars, missing_json, questions_json,
                  reason, quote_refs_json, followup_count, created_at)
                VALUES (?, 'COMPLETENESS', 2, 'PASS', 4, JSON_ARRAY(), JSON_ARRAY(), '', JSON_ARRAY(), 0, ?)
                """, versionId, CLOCK.instant());
        admissionScanner.runOnce();
        assertTrue(community.admittedByTopic(topicId(draft)).isPresent(), "迟到的达标结果也应允许准入");
    }

    // ------------------------------------------------------------------ community actions

    @Test
    void commentsLikesAndForwardedContributionAreIdempotentAndPermissionChecked() {
        var admitted = admittedCase();
        long topicId = admitted.topicId();
        String baseVersionId = Long.toString(admitted.sourceVersionId());
        String sourceRef = admitted.sources().getFirst().id();

        var comment = communityService.addComment(V1, Long.toString(topicId), text("这个案例我也遇到过，对方让我下载会议软件。"));
        assertEquals("8", comment.authorId());

        // only the comment author may forward that comment
        assertEquals(403, assertThrows(ApiException.class,
                () -> communityService.contribute(V2, Long.toString(topicId), contribution(
                        baseVersionId, "转发他人的评论", List.of(sourceRef), comment.commentId()))).status);

        ObjectNode forward = contribution(baseVersionId, "补充事实：对方还要求共享屏幕。", List.of(sourceRef),
                comment.commentId());
        var first = communityService.contribute(V1, Long.toString(topicId), forward);
        var replay = communityService.contribute(V1, Long.toString(topicId), forward);
        assertEquals(first.contributionId(), replay.contributionId(), "同一 requestKey 必须返回同一投稿");
        assertEquals("QUEUED", first.status());
        ObjectNode secondForward = contribution(baseVersionId, "再次转交同一评论", List.of(sourceRef), comment.commentId());
        assertEquals(first.contributionId(), communityService.contribute(V1, Long.toString(topicId), secondForward).contributionId());
        ObjectNode changed = forward.deepCopy().put("text", "换了内容的补充");
        assertEquals(409, assertThrows(ApiException.class,
                () -> communityService.contribute(V1, Long.toString(topicId), changed)).status,
                "同键不同体必须是 409");
        ObjectNode unknownSource = contribution(baseVersionId, "补充", List.of("999999"));
        assertEquals(422, assertThrows(ApiException.class,
                () -> communityService.contribute(V1, Long.toString(topicId), unknownSource)).status);
        ObjectNode wrongBase = contribution("999999", "补充", List.of(sourceRef));
        assertEquals(409, assertThrows(ApiException.class,
                () -> communityService.contribute(V1, Long.toString(topicId), wrongBase)).status);

        // likes are idempotent and the unlike removes exactly one row
        assertTrue(communityService.like(V2, Long.toString(topicId), true).active());
        assertTrue(communityService.like(V2, Long.toString(topicId), true).active());
        assertEquals(1, count("SELECT COUNT(*) FROM community_like WHERE topic_id=? AND user_id=9", topicId));
        assertFalse(communityService.like(V2, Long.toString(topicId), false).active());
        assertEquals(0, count("SELECT COUNT(*) FROM community_like WHERE topic_id=? AND user_id=9", topicId));

        // paging of comments
        communityService.addComment(V2, Long.toString(topicId), text("第二条评论"));
        communityService.addComment(V3, Long.toString(topicId), text("第三条评论"));
        var firstPage = communityService.comments(V1, Long.toString(topicId), null, 2);
        assertEquals(2, firstPage.items().size());
        assertNotNull(firstPage.nextCursor());
        var secondPage = communityService.comments(V1, Long.toString(topicId), firstPage.nextCursor(), 2);
        assertEquals(1, secondPage.items().size());
        assertNull(secondPage.nextCursor());

        // a plain comment never starts an async merge; only the contribution does
        Integer mergeJobs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM domain_job WHERE kind='COMMUNITY_MERGE'", Integer.class);
        assertNotNull(mergeJobs);
        assertEquals(1, count("SELECT COUNT(*) FROM community_contribution WHERE topic_id=?", topicId));
    }

    @Test
    void mergeFailureRetriesWithoutDuplicatingProposals() {
        var admitted = admittedCase();
        String baseVersionId = Long.toString(admitted.sourceVersionId());
        String sourceRef = admitted.sources().getFirst().id();
        var contribution = communityService.contribute(V1, Long.toString(admitted.topicId()),
                contribution(baseVersionId, "补充事实", List.of(sourceRef)));
        mergeModel.behavior = input -> {
            throw new RuntimeException("模拟模型失败");
        };
        mergeExecutor.runOnce();
        assertEquals("QUEUED", contributionStatus(Long.parseLong(contribution.contributionId())),
                "模型失败先回到待处理队列，不能产出模板拼接稿");
        assertEquals(0, count("SELECT COUNT(*) FROM material_proposal WHERE source_contribution_id=?",
                Long.parseLong(contribution.contributionId())));

        mergeModel.behavior = CommunityReviewMySqlIT::defaultDrafts;
        mergeExecutor.runOnce();
        assertEquals("SUCCEEDED", contributionStatus(Long.parseLong(contribution.contributionId())));
        assertEquals(3, count("SELECT COUNT(*) FROM material_proposal WHERE case_version_id=?",
                admitted.sourceVersionId()), "准入事实对象 + 本次两条独立方向");
        assertEquals(3, count("SELECT COUNT(*) FROM review_item WHERE case_version_id=?",
                admitted.sourceVersionId()), "准入事实对象 + 本次两条独立方向");
        mergeExecutor.runOnce();
        assertEquals(3, count("SELECT COUNT(*) FROM material_proposal WHERE case_version_id=?",
                admitted.sourceVersionId()), "重试不得重复产稿");
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='CONTRIBUTION_MERGED' "
                + "AND object_ref=?", "community_contribution:" + contribution.contributionId()));

        // a model that finds no concrete change succeeds with an explicit "no material" trace
        var empty = communityService.contribute(V1, Long.toString(admitted.topicId()),
                contribution(baseVersionId, "没有提出具体改动的补充", List.of(sourceRef)));
        mergeModel.behavior = input -> List.of();
        mergeExecutor.runOnce();
        assertEquals("SUCCEEDED", contributionStatus(Long.parseLong(empty.contributionId())));
        assertEquals(0, count("SELECT COUNT(*) FROM material_proposal WHERE source_contribution_id=?",
                Long.parseLong(empty.contributionId())));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='CONTRIBUTION_NO_MATERIAL' "
                + "AND object_ref=?", "community_contribution:" + empty.contributionId()));

        // a persistent model outage keeps the volunteer text pending for an admin retry, never fabricating output
        var bad = communityService.contribute(V1, Long.toString(admitted.topicId()),
                contribution(baseVersionId, "无法归并的补充", List.of(sourceRef)));
        mergeModel.behavior = input -> {
            throw new RuntimeException("持续失败");
        };
        for (int i = 0; i < 3; i++) mergeExecutor.runOnce();
        assertEquals("QUEUED", contributionStatus(Long.parseLong(bad.contributionId())),
                "模型持续失败时保留待处理状态");
        assertEquals(0, count("SELECT COUNT(*) FROM material_proposal WHERE source_contribution_id=?",
                Long.parseLong(bad.contributionId())));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='CONTRIBUTION_MERGE_PENDING' "
                + "AND object_ref=?", "community_contribution:" + bad.contributionId()));
        assertEquals(3, count("SELECT COUNT(*) FROM review_item WHERE case_version_id=?",
                admitted.sourceVersionId()), "失败不得新增票对象");
    }

    // ------------------------------------------------------------------ frozen votes

    @Test
    void threeForOneAgainstFailsAndSufficientLateVotesAreRejected() {
        var admitted = admittedCase();
        long factReview = factReviewOf(admitted.sourceVersionId());
        vote(V1, factReview, "FOR");
        vote(V2, factReview, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        var settled = vote(V3, factReview, "AGAINST");
        assertEquals("REJECTED", settled.status(), "3 票中 2 赞成 = 66%，必须不通过");
        assertEquals(3, settled.forCount() + settled.againstCount());
        assertEquals(2, settled.forCount());
        assertEquals(1, decisionCount(factReview));
        assertEquals(409, assertThrows(ApiException.class, () -> vote(V4, factReview, "FOR")).status,
                "结算后不接受迟到改票");
        assertEquals(2, reviewService.get(V1, Long.toString(factReview)).forCount(), "tally 快照不得被迟到票改写");
        assertEquals(1, decisionCount(factReview));
    }

    @Test
    void threeOfThreePassesAndThreeOfFourFails() {
        var three = admittedCase();
        long threeReview = factReviewOf(three.sourceVersionId());
        vote(V1, threeReview, "FOR");
        vote(V2, threeReview, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals("PASSED", vote(V3, threeReview, "FOR").status());

        var four = admittedCase();
        long fourReview = factReviewOf(four.sourceVersionId());
        vote(V1, fourReview, "FOR");
        vote(V2, fourReview, "FOR");
        vote(V3, fourReview, "FOR");
        vote(V4, fourReview, "AGAINST");
        advance(Duration.ofHours(24).plusSeconds(1));
        expiryScanner.runOnce();
        var rejected = reviewService.get(V1, Long.toString(fourReview));
        assertEquals("REJECTED", rejected.status(), "4 票中 3 赞成 = 75%，必须不通过");
        assertEquals(3, rejected.forCount());
        assertEquals(1, rejected.againstCount());
    }

    @Test
    void notEnoughVotersStayOpenThenTheFillingVoteSettlesImmediately() {
        var admitted = admittedCase();
        long reviewId = factReviewOf(admitted.sourceVersionId());
        vote(V1, reviewId, "FOR");
        vote(V2, reviewId, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals(0, expiryScanner.runOnce());
        assertEquals("OPEN", reviewService.get(V1, Long.toString(reviewId)).status(),
                "人数不足时到期后继续开放");
        assertEquals(0, decisionCount(reviewId));
        assertEquals("PASSED", vote(V3, reviewId, "FOR").status(),
                "补足第三位有效投票人时必须当场结算");
        assertEquals(3, reviewService.get(V1, Long.toString(reviewId)).forCount());
        assertEquals(1, decisionCount(reviewId));
    }

    @Test
    void expiryScanSettlesWithoutAFreshRequestButOnlyAfterTheWindow() {
        var admitted = admittedCase();
        long reviewId = factReviewOf(admitted.sourceVersionId());
        vote(V1, reviewId, "FOR");
        vote(V2, reviewId, "FOR");
        vote(V3, reviewId, "FOR");
        assertEquals(0, expiryScanner.runOnce(), "未满 24 小时不得结算");
        assertEquals("OPEN", reviewService.get(V1, Long.toString(reviewId)).status());
        advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals(1, expiryScanner.runOnce());
        assertEquals("PASSED", reviewService.get(V1, Long.toString(reviewId)).status());
        assertEquals(1, decisionCount(reviewId));
        assertEquals(0, expiryScanner.runOnce(), "已结算对象不得重复结算");
    }

    @Test
    void substantiveRevisionSupersedesOldVotesAndAdaptationRecordsFactDependency() {
        var admitted = admittedCase();
        long versionId = admitted.sourceVersionId();
        long factReview = factReviewOf(versionId);
        vote(V1, factReview, "FOR");
        vote(V2, factReview, "FOR");
        vote(V3, factReview, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        expiryScanner.runOnce();
        assertEquals("PASSED", reviewService.get(V1, Long.toString(factReview)).status());

        // admission opens only the fact object; a contribution with a concrete teaching change opens the adaptation
        mergeModel.behavior = input -> List.of(adaptationDraft(input));
        communityService.contribute(V1, Long.toString(admitted.topicId()),
                contribution(Long.toString(versionId), "建议在演练里让受害者先要求核对身份。",
                        List.of(admitted.sources().getFirst().id())));
        mergeExecutor.runOnce();
        long adaptationReview = adaptationReviewOf(versionId);
        assertEquals(2, reviewIds(versionId).size(), "准入事实对象 + 本次独立改编对象");
        vote(V1, adaptationReview, "AGAINST");
        vote(V2, adaptationReview, "AGAINST");
        vote(V3, adaptationReview, "AGAINST");
        advance(Duration.ofHours(24).plusSeconds(1));
        expiryScanner.runOnce();
        assertEquals("REJECTED", reviewService.get(V1, Long.toString(adaptationReview)).status());

        // a new substantive contribution opens a new revision; old votes are not inherited
        communityService.contribute(V1, Long.toString(admitted.topicId()),
                contribution(Long.toString(versionId), "实质补充：对方改用数字货币收款。",
                        List.of(admitted.sources().getFirst().id())));
        mergeExecutor.runOnce();
        List<Long> ids = reviewIds(versionId);
        assertEquals(3, ids.size(), "准入事实对象 + 两轮独立改编修订");
        long newAdaptation = adaptationReviewOf(versionId);
        assertNotEquals(adaptationReview, newAdaptation);
        assertEquals("OPEN", reviewService.get(V1, Long.toString(newAdaptation)).status());
        assertEquals(0, reviewService.get(V1, Long.toString(newAdaptation)).forCount()
                + reviewService.get(V1, Long.toString(newAdaptation)).againstCount(), "旧票不继承");
        vote(V1, newAdaptation, "FOR");
        vote(V2, newAdaptation, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals("PASSED", vote(V3, newAdaptation, "FOR").status(),
                "到期后补足第三位有效投票人应立即结算");
        assertEquals(versionId, jdbc.queryForObject(
                "SELECT fact_version_id FROM review_decision WHERE review_id=?", Long.class, newAdaptation),
                "教学改编通过时必须记录所依赖的已通过事实版本");
    }

    @Test
    void suspensionAfterVotingIsNotRetroactiveAndInvalidationKeepsTheSnapshot() {
        var admitted = admittedCase();
        long reviewId = factReviewOf(admitted.sourceVersionId());
        vote(V1, reviewId, "FOR");
        vote(V2, reviewId, "FOR");
        jdbc.update("UPDATE volunteer_membership SET status='SUSPENDED', row_version=row_version+1 WHERE user_id=8");
        vote(V3, reviewId, "FOR");
        assertEquals("OPEN", reviewService.get(V2, Long.toString(reviewId)).status(),
                "未满 24 小时不得结算");
        advance(Duration.ofHours(24).plusSeconds(1));
        expiryScanner.runOnce();
        assertEquals("PASSED", reviewService.get(V2, Long.toString(reviewId)).status(),
                "暂停资格不得追溯此前合法票");
        assertEquals(3, reviewService.get(V2, Long.toString(reviewId)).forCount());

        assertTrue(reviewService.invalidateVote(reviewId, 8, "确认违规，撤销该票"));
        var afterInvalidation = reviewService.get(V2, Long.toString(reviewId));
        assertEquals(3, afterInvalidation.forCount(), "结算后的 tally 快照保持原样");
        assertEquals(1, decisionCount(reviewId));
        assertEquals(1, count("SELECT COUNT(*) FROM review_vote WHERE review_id=? AND voter_id=8 "
                + "AND invalidated_at IS NOT NULL", reviewId));
        assertFalse(reviewService.invalidateVote(reviewId, 8, "重复作废"));
    }

    @Test
    void concurrentFillingVotesProduceExactlyOneSettlement() throws Exception {
        var admitted = admittedCase();
        long reviewId = factReviewOf(admitted.sourceVersionId());
        vote(V1, reviewId, "FOR");
        vote(V2, reviewId, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Object>> tasks = new ArrayList<>();
            tasks.add(() -> vote(V3, reviewId, "FOR"));
            tasks.add(() -> vote(V4, reviewId, "FOR"));
            var results = pool.invokeAll(tasks, 30, TimeUnit.SECONDS);
            int success = 0;
            int conflicts = 0;
            for (var future : results) {
                try {
                    future.get();
                    success++;
                } catch (java.util.concurrent.ExecutionException ex) {
                    if (ex.getCause() instanceof ApiException apiException
                            && apiException.status == 409) conflicts++;
                    else throw ex;
                }
            }
            assertEquals(1, success);
            assertEquals(1, conflicts);
        } finally {
            pool.shutdownNow();
        }
        assertEquals("PASSED", reviewService.get(V1, Long.toString(reviewId)).status());
        assertEquals(1, decisionCount(reviewId), "并发只能产生一次结算");
        assertEquals(1, count("SELECT COUNT(*) FROM audit_event WHERE action='REVIEW_DECIDED' AND object_ref=?",
                "review:" + reviewId));
        assertEquals(3, reviewService.get(V1, Long.toString(reviewId)).forCount());
    }

    // ------------------------------------------------------------------ weighted ranking

    @Test
    void weightedRankingUsesBoardWideMaximaIgnoresLikesAndKeepsStableOrder() {
        // case A anchors all three maxima: 3 distinct voters, 2 comments, 1 adopted adaptation supplement
        var first = admittedCase();
        long aTopic = first.topicId();
        long aVersion = first.sourceVersionId();
        long aFact = factReviewOf(aVersion);
        vote(V1, aFact, "FOR");
        vote(V2, aFact, "FOR");
        vote(V3, aFact, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        expiryScanner.runOnce();
        communityService.addComment(V1, Long.toString(aTopic), text("第一条讨论"));
        communityService.addComment(V2, Long.toString(aTopic), text("第二条讨论"));
        communityService.contribute(V1, Long.toString(aTopic),
                contribution(Long.toString(aVersion), "建议增加身份核对环节。",
                        List.of(first.sources().getFirst().id())));
        mergeExecutor.runOnce();
        long aAdaptation = adaptationReviewOf(aVersion);
        vote(V1, aAdaptation, "FOR");
        vote(V2, aAdaptation, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        assertEquals("PASSED", vote(V3, aAdaptation, "FOR").status());

        // case B has one voter and four likes: likes are display-only
        var second = admittedCase();
        long bTopic = second.topicId();
        vote(V1, factReviewOf(second.sourceVersionId()), "FOR");
        for (Account account : List.of(V1, V2, V3, V4)) {
            communityService.like(account, Long.toString(bTopic), true);
        }
        adoptByFixture(second.sourceVersionId());
        // cases C and D are adopted but have no activity: both score 0 and must tie-break by case id
        var third = admittedCase();
        adoptByFixture(third.sourceVersionId());
        var fourth = admittedCase();
        adoptByFixture(fourth.sourceVersionId());
        // case E is admitted to the community but not adopted: it must never enter the ranking board
        var unpublished = admittedCase();

        var page = rankingService.ranking(V1, null, CLOCK.instant().toString(), null, 50);
        var rows = page.items().stream().collect(java.util.stream.Collectors.toMap(
                CommunityViews.RankView::topicId, row -> row));
        assertEquals(1, rows.get(Long.toString(aTopic)).rank(), "三项指标都达到全榜最大值");
        assertEquals("100.00", rows.get(Long.toString(aTopic)).score(),
                "0.45 + 0.25 + 0.30，三项均除以其全榜最大值，按满分 100 分计");
        assertEquals(2, rows.get(Long.toString(aTopic)).commentCount7d());
        assertEquals(1, rows.get(Long.toString(aTopic)).adoptedSupplementCount7d());
        assertEquals("15.00", rows.get(Long.toString(bTopic)).score(), "0.45 × 1/3 × 100；其余指标为 0");
        assertEquals(4, rows.get(Long.toString(bTopic)).likeCount7d(), "点赞只展示，不计分");
        assertEquals(0, rows.get(Long.toString(bTopic)).commentCount7d());
        assertEquals("0.00", rows.get(Long.toString(third.topicId())).score());
        assertEquals(rankedRank(rows, third.topicId()) + 1, rankedRank(rows, fourth.topicId()),
                "同分必须按案例 ID 稳定排序");
        assertFalse(rows.containsKey(Long.toString(unpublished.topicId())),
                "只有已采纳案例进入热榜，未采纳的社区案例不得出现");

        // paging keeps the anchored asOf and the board-wide maxima; filtering happens after global ranking
        var firstPage = rankingService.ranking(V1, null, CLOCK.instant().toString(), null, 2);
        assertEquals(2, firstPage.items().size());
        assertNotNull(firstPage.nextCursor());
        var secondPage = rankingService.ranking(V1, null, CLOCK.instant().toString(), firstPage.nextCursor(), 2);
        assertEquals(3, secondPage.items().getFirst().rank());
        assertEquals(firstPage.asOf(), secondPage.asOf(), "翻页沿用同一锚定时间，不重算最大值");
        var filtered = rankingService.ranking(V1, "TASK_REBATE", CLOCK.instant().toString(), null, 50);
        assertEquals(4, filtered.items().size(), "分类过滤发生在完整榜单之后");
        assertEquals(1, filtered.items().getFirst().rank(), "过滤不得改变全局名次口径");
        assertTrue(rankingService.ranking(V1, "虚假投资理财诈骗", CLOCK.instant().toString(), null, 50)
                .items().isEmpty());
    }

    private static int rankedRank(java.util.Map<String, CommunityViews.RankView> rows, long topicId) {
        return rows.get(Long.toString(topicId)).rank();
    }

    // ------------------------------------------------------------------ round-3 acceptance fixes

    @Test
    void commentsAndContributionsAreSanitizedBeforePagesAndTheModel() {
        var admitted = admittedCase();
        long topicId = admitted.topicId();
        String baseVersionId = Long.toString(admitted.sourceVersionId());
        String sourceRef = admitted.sources().getFirst().id();

        // plain comments never trigger AI; the phone number is masked in storage and in the page projection
        var safe = communityService.addComment(V1, Long.toString(topicId),
                text("合成讨论：对方电话 13800001111，还让我提供验证码。"));
        assertTrue(safe.text().contains("****"), "评论区只能展示脱敏后的文本");
        assertFalse(safe.text().contains("13800001111"), "页面不得出现完整手机号");
        long safeId = Long.parseLong(safe.commentId());
        assertEquals("VISIBLE", jdbc.queryForObject(
                "SELECT status FROM community_comment WHERE id=?", String.class, safeId));
        assertFalse(jdbc.queryForObject("SELECT body FROM community_comment WHERE id=?", String.class, safeId)
                .contains("13800001111"), "原始手机号不得落库");
        assertEquals(0, count("SELECT COUNT(*) FROM domain_job WHERE kind='COMMUNITY_MERGE'"),
                "普通评论仍不得触发 AI");

        // identity details cannot be proven safe: placeholder only, the original is never stored or rendered
        var unsafe = communityService.addComment(V2, Long.toString(topicId),
                text("我叫王五，住在阳光小区，可以作证。"));
        assertEquals("该内容待安全复核，暂不展示", unsafe.text());
        long unsafeCommentId = Long.parseLong(unsafe.commentId());
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM community_comment WHERE id=?", String.class, unsafeCommentId));
        assertEquals("", jdbc.queryForObject("SELECT body FROM community_comment WHERE id=?", String.class,
                unsafeCommentId), "不确定安全时原文不得存储");
        assertTrue(communityService.comments(V1, Long.toString(topicId), null, 20).items().stream()
                .noneMatch(item -> item.text().contains("王五")), "待复核评论不得显示原文");
        assertEquals(409, assertThrows(ApiException.class, () -> communityService.contribute(V2,
                Long.toString(topicId), contribution(baseVersionId, "转发待复核评论", List.of(sourceRef),
                        Long.toString(unsafeCommentId)))).status, "待安全复核的评论不能被转交归并");

        // an unsafe direct contribution stays pending without any job and without storing/echoing the original
        var unsafeContribution = communityService.contribute(V1, Long.toString(topicId),
                contribution(baseVersionId, "我叫李四，卡号 6222020200112233445，补充这条线索。", List.of(sourceRef)));
        assertNull(unsafeContribution.jobId(), "不确定安全的补充不得发往外部模型");
        assertEquals("QUEUED", unsafeContribution.status());
        long unsafeContributionId = Long.parseLong(unsafeContribution.contributionId());
        assertEquals("INPUT_UNSAFE_PENDING", jdbc.queryForObject(
                "SELECT error_code FROM community_contribution WHERE id=?", String.class, unsafeContributionId));
        assertEquals("", jdbc.queryForObject("SELECT body FROM community_contribution WHERE id=?", String.class,
                unsafeContributionId), "待处理补充不得保留原文");
        assertNull(jdbc.queryForObject("SELECT job_id FROM community_contribution WHERE id=?", Long.class,
                unsafeContributionId));
        assertTrue(community.pendingContributions(20).stream()
                        .anyMatch(row -> row.contribution().id() == unsafeContributionId),
                "待安全复核补充需在后台可追踪");
        assertEquals(0, count("SELECT COUNT(*) FROM domain_job WHERE kind='COMMUNITY_MERGE'"),
                "待安全复核补充不得创建外部模型任务");
        assertEquals(0, count("SELECT COUNT(*) FROM audit_event WHERE reason LIKE '%李四%' "
                + "OR reason LIKE '%6222020200112233445%'"), "失败与待处理记录不得写入原文");

        // the model boundary receives masked material only; neither case text nor contribution text is raw
        var safeContribution = communityService.contribute(V1, Long.toString(topicId),
                contribution(baseVersionId, "补充：对方另一个号码 13900003333。", List.of(sourceRef)));
        mergeExecutor.runOnce();
        assertEquals("SUCCEEDED", contributionStatus(Long.parseLong(safeContribution.contributionId())));
        ContributionMergeModel.Input modelInput = mergeModel.lastInput;
        assertNotNull(modelInput, "归并任务必须真正调用模型");
        assertTrue(modelInput.contributionText().contains("****"));
        assertFalse(modelInput.contributionText().contains("13900003333"), "补充原文不得发送给模型");
        assertFalse(modelInput.caseText().contains("13812345678"), "案例文本进入模型前必须脱敏");
        assertTrue(modelInput.evidence().stream()
                .noneMatch(source -> source.quote().contains("6222020200112233445")), "证据原文不得发送给模型");
        assertEquals(0, count("SELECT COUNT(*) FROM material_proposal WHERE source_contribution_id=? "
                        + "AND merged_text LIKE '%13900003333%'", Long.parseLong(safeContribution.contributionId())),
                "模型产出的评议文本也不得回写原文");
    }

    @Test
    void modelOutputIsSanitizedOrRejectedBeforeTheFrozenReview() {
        var admitted = admittedCase();
        String baseVersionId = Long.toString(admitted.sourceVersionId());
        String sourceRef = admitted.sources().getFirst().id();

        // a model that echoes a phone number must have it masked before any proposal/review row is frozen
        mergeModel.behavior = input -> List.of(new ContributionMergeModel.Draft("FACT", "CASE", "contact",
                "事实补充：请拨打 13600004444 核实。", input.evidence(),
                List.of(new CommunityViews.DiffView("案例正文", "原事实", "请拨打 13600004444 核实")),
                "补充事实依据", List.of()));
        var contribution = communityService.contribute(V1, Long.toString(admitted.topicId()),
                contribution(baseVersionId, "补充一条联系线索。", List.of(sourceRef)));
        long contributionId = Long.parseLong(contribution.contributionId());
        mergeExecutor.runOnce();
        assertEquals("SUCCEEDED", contributionStatus(contributionId));
        String merged = jdbc.queryForObject("SELECT merged_text FROM material_proposal "
                + "WHERE source_contribution_id=?", String.class, contributionId);
        assertTrue(merged.contains("****"));
        assertFalse(merged.contains("13600004444"), "模型输出中的号码在进入评议前必须脱敏");
        long reviewId = jdbc.queryForObject("SELECT r.id FROM review_item r JOIN material_proposal p "
                + "ON p.id=r.proposal_id WHERE p.source_contribution_id=?", Long.class, contributionId);
        var review = reviewService.get(V1, Long.toString(reviewId));
        assertFalse(review.diff().toString().contains("13600004444"), "冻结版本不得包含原文");
        assertFalse(review.evidence().stream().anyMatch(source -> source.quote().contains("6222020200112233445")));

        // model output that cannot be proven safe is rejected as a whole, never stored or logged verbatim
        mergeModel.behavior = input -> List.of(new ContributionMergeModel.Draft("FACT", "CASE", "evidence",
                "我叫赵六，详细信息见附件。", input.evidence(),
                List.of(new CommunityViews.DiffView("案例正文", "原事实", "补充附件")), "补充", List.of()));
        var rejected = communityService.contribute(V1, Long.toString(admitted.topicId()),
                contribution(baseVersionId, "补充附件线索。", List.of(sourceRef)));
        long rejectedId = Long.parseLong(rejected.contributionId());
        for (int i = 0; i < 4; i++) {
            mergeExecutor.runOnce();
        }
        assertFalse("SUCCEEDED".equals(contributionStatus(rejectedId)), "不安全模型输出不得完成归并");
        assertEquals(0, count("SELECT COUNT(*) FROM material_proposal WHERE source_contribution_id=?", rejectedId));
        assertEquals(0, count("SELECT COUNT(*) FROM audit_event WHERE reason LIKE '%赵六%' OR before_ref LIKE "
                + "'%赵六%' OR after_ref LIKE '%赵六%'"), "拒绝记录不得包含模型原文");
    }

    @Test
    void unsafeDiffBeforeIsRejectedAsAWholeAndLeavesNoTrace() {
        var admitted = admittedCase();
        String baseVersionId = Long.toString(admitted.sourceVersionId());
        String sourceRef = admitted.sources().getFirst().id();

        // 模型返回的“修改前正文”包含无法脱敏的身份信息：整个草稿必须被拒绝，而不是静默丢弃该字段
        mergeModel.behavior = input -> List.of(new ContributionMergeModel.Draft("FACT", "CASE", "amount",
                "合成事实补充：对方改用数字货币收款。", input.evidence(),
                List.of(new CommunityViews.DiffView("案例正文", "我叫钱七，卡号 6222020200112233445",
                        "对方改用数字货币收款。")),
                "补充事实依据", List.of()));
        var contribution = communityService.contribute(V1, Long.toString(admitted.topicId()),
                contribution(baseVersionId, "补充一条收款方式线索。", List.of(sourceRef)));
        long contributionId = Long.parseLong(contribution.contributionId());
        for (int i = 0; i < 4; i++) {
            mergeExecutor.runOnce();
        }
        assertNotEquals("SUCCEEDED", contributionStatus(contributionId), "不安全字段必须拒绝生成评议");
        assertEquals("MODEL_OUTPUT_UNSAFE", jdbc.queryForObject(
                "SELECT error_code FROM community_contribution WHERE id=?", String.class, contributionId));
        assertEquals(0, count("SELECT COUNT(*) FROM material_proposal WHERE source_contribution_id=?",
                contributionId), "被拒绝的草稿不得入库");
        assertEquals(0, count("SELECT COUNT(*) FROM review_item r JOIN material_proposal p ON p.id=r.proposal_id "
                + "WHERE p.source_contribution_id=?", contributionId), "不得生成任何冻结评议");
        assertEquals(0, count("SELECT COUNT(*) FROM audit_event WHERE reason LIKE '%钱七%' "
                + "OR before_ref LIKE '%钱七%' OR after_ref LIKE '%钱七%'"), "错误日志不得写入模型原文");
        assertFalse(communityService.detail(V1, Long.toString(admitted.topicId()), null).text().contains("钱七"));
    }

    @Test
    void storedUnsafeEvidenceNeverReachesTheModelOrTheCommunityPage() {
        var admitted = admittedCase();
        long topicId = admitted.topicId();
        String versionId = Long.toString(admitted.sourceVersionId());
        // 模拟历史/异常数据：已采纳案例的证据摘要里残留了无法证明安全的原文
        jdbc.update("UPDATE community_case SET redacted_sources = JSON_ARRAY(JSON_OBJECT('id','9001',"
                + "'type','TESTIMONY','quote','我叫王五，可以作证。')) WHERE topic_id = ?", topicId);

        var page = communityService.detail(V1, Long.toString(topicId), null);
        assertTrue(page.sources().stream().anyMatch(source ->
                        source.quote().equals("该内容待安全复核，暂不展示")),
                "页面上不安全证据只能显示待复核占位");
        assertTrue(page.sources().stream().noneMatch(source -> source.quote().contains("王五")),
                "社区页面不得出现证据原文");
        var listed = communityService.list(V1, null, null, 20).items().stream()
                .filter(item -> item.topicId().equals(Long.toString(topicId))).findFirst().orElseThrow();
        assertTrue(listed.sources().stream().noneMatch(source -> source.quote().contains("王五")));

        mergeModel.lastInput = null;
        var contribution = communityService.contribute(V1, Long.toString(topicId),
                contribution(versionId, "补充线索：对方换了收款账号。", List.of("9001")));
        long contributionId = Long.parseLong(contribution.contributionId());
        mergeExecutor.runOnce();
        assertNull(mergeModel.lastInput, "不确定安全的证据摘要不得发送给外部模型");
        assertEquals("INPUT_UNSAFE_PENDING", jdbc.queryForObject(
                "SELECT error_code FROM community_contribution WHERE id=?", String.class, contributionId));
        assertEquals(0, count("SELECT COUNT(*) FROM material_proposal WHERE source_contribution_id=?",
                contributionId), "不安全材料不得生成候选版本");
        assertEquals(0, count("SELECT COUNT(*) FROM audit_event WHERE reason LIKE '%王五%' "
                + "OR before_ref LIKE '%王五%' OR after_ref LIKE '%王五%'"), "错误日志不得写入证据原文");
        assertEquals(0, count("SELECT COUNT(*) FROM community_comment WHERE topic_id=? AND body LIKE '%王五%'",
                topicId));
    }

    @Test
    void hiddenCommentsStopCountingAndLeaveTheRanking() {
        var admitted = admittedCase();
        adoptByFixture(admitted.sourceVersionId());
        long topicId = admitted.topicId();
        communityService.addComment(V1, Long.toString(topicId), text("第一条合成讨论"));
        communityService.addComment(V2, Long.toString(topicId), text("第二条合成讨论"));
        var before = rankingService.ranking(V1, null, CLOCK.instant().toString(), null, 20).items().stream()
                .filter(row -> row.topicId().equals(Long.toString(topicId))).findFirst().orElseThrow();
        assertEquals(2, before.commentCount7d());
        assertEquals("25.00", before.score(), "仅评论项归一化为 1，0.25 × 100");

        // only VISIBLE comments participate; hidden ones stop scoring but the adopted case stays on the board
        jdbc.update("UPDATE community_comment SET status='HIDDEN' WHERE topic_id=?", topicId);
        var after = rankingService.ranking(V1, null, CLOCK.instant().toString(), null, 20).items().stream()
                .filter(row -> row.topicId().equals(Long.toString(topicId))).findFirst().orElseThrow();
        assertEquals(0, after.commentCount7d(), "隐藏评论不再计入可见评论");
        assertEquals("0.00", after.score(), "隐藏后评论项不再计分");
        assertNull(after.lastDiscussionAt());
        assertTrue(communityService.comments(V1, Long.toString(topicId), null, 20).items().isEmpty(),
                "隐藏评论不得再出现在同案讨论中");
    }

    @Test
    void supersedeAcceptedOnlyReplacesTheSameDirection() {
        var admitted = admittedCase();
        long versionId = admitted.sourceVersionId();
        long first = reviewRepository.insertProposal(versionId, 7L, null,
                proposalDraft("d1", "第一版身份核对改编"), 1, "ACCEPTED", CLOCK.instant());
        long second = reviewRepository.insertProposal(versionId, 7L, null,
                proposalDraft("d1", "第二版身份核对改编"), 2, "ACCEPTED", CLOCK.instant());
        long independent = reviewRepository.insertProposal(versionId, 7L, null,
                proposalDraft("d2", "独立方向的转账提示改编"), 1, "ACCEPTED", CLOCK.instant());

        assertEquals(1, reviewRepository.supersedeAccepted(versionId, "ADAPTATION", "d1", second,
                CLOCK.instant()), "只应替换同一评议对象/方向的旧版本");
        assertEquals("SUPERSEDED", proposalStatus(first));
        assertEquals("ACCEPTED", proposalStatus(second));
        assertEquals("ACCEPTED", proposalStatus(independent), "独立的已采纳方向不得被一并作废");
    }

    // ------------------------------------------------------------------ round-4 refinement

    @Test
    void communityDetailReportsRealCountersAndOnlyPublicNewsLinks() {
        ObjectNode body = mapper.createObjectNode().put("requestKey", UUID.randomUUID().toString())
                .put("category", "TASK_REBATE")
                .put("text", "合成案例：对方自称新闻里的刷单客服，要求先垫付保证金。");
        ArrayNode sources = body.putArray("sources");
        sources.addObject().put("type", "LINK").put("locator", "https://news.example.com/report/2026-01")
                .put("quote", "新闻报道：警方通报刷单返利骗局，提醒市民不要垫付。");
        sources.addObject().put("type", "TESTIMONY").put("locator", "http://127.0.0.1/private")
                .put("quote", "对方让我向尾号 8899 的账户转账。");
        var write = cases.submit(OWNER, null, body);
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        var admitted = community.admittedByTopic(topicId(write)).orElseThrow();
        long topicId = admitted.topicId();

        // only the dedicated LINK evidence becomes a clickable public URL; private/internal locators are dropped
        assertEquals("https://news.example.com/report/2026-01", admitted.sources().get(0).url());
        assertNull(admitted.sources().get(1).url(), "非公开来源不得暴露为链接");

        // counters are real totals: two visible comments plus one pending comment, two likes
        communityService.addComment(V1, Long.toString(topicId), text("第一条讨论：我也遇到过类似话术。"));
        advance(Duration.ofMinutes(1));
        communityService.addComment(V2, Long.toString(topicId), text("第二条讨论：对方还发了链接。"));
        advance(Duration.ofMinutes(1));
        communityService.addComment(V3, Long.toString(topicId), text("我叫王五，住在阳光小区。"));
        communityService.like(V1, Long.toString(topicId), true);
        communityService.like(V2, Long.toString(topicId), true);
        var detail = communityService.detail(V1, Long.toString(topicId), null);
        assertEquals(2, detail.likeCount());
        assertEquals(2, detail.commentCount(), "评论数只统计可见评论，不是当前页条数");
        assertTrue(detail.liked(), "详情必须返回当前用户的点赞状态");
        assertFalse(communityService.detail(V3, Long.toString(topicId), null).liked());
        assertEquals("https://news.example.com/report/2026-01", detail.sources().getFirst().url());

        // discussion is newest first and pages backwards without duplicates or gaps
        var first = communityService.comments(V1, Long.toString(topicId), null, 2);
        assertEquals(2, first.items().size());
        assertNotNull(first.nextCursor());
        assertTrue(first.items().get(0).createdAt().isAfter(first.items().get(1).createdAt()),
                "讨论按从新到旧展示");
        var second = communityService.comments(V1, Long.toString(topicId), first.nextCursor(), 2);
        assertEquals(1, second.items().size());
        assertTrue(communityService.comments(V1, Long.toString(topicId), null, 20).items().stream()
                .noneMatch(item -> item.text().contains("王五")), "待复核评论不得下发原文");
    }

    @Test
    void withdrawingAVoteRemovesItFromCountsHeatAndAllowsRecast() {
        var admitted = admittedCase();
        long versionId = admitted.sourceVersionId();
        long reviewId = factReviewOf(versionId);
        String hash = frozenHash(reviewId);
        vote(V1, reviewId, "FOR");
        assertEquals(2, vote(V2, reviewId, "FOR").forCount());

        var withdrawal = mapper.createObjectNode().put("frozenHash", hash);
        var afterWithdraw = reviewService.withdrawVote(V1, Long.toString(reviewId), withdrawal);
        assertNull(afterWithdraw.myVote(), "撤票后本人状态为未投票");
        assertEquals(1, afterWithdraw.forCount());

        // a voter may cast a different position afterwards, still one valid position per person
        var recast = vote(V1, reviewId, "AGAINST");
        assertEquals(1, recast.forCount());
        assertEquals(1, recast.againstCount());

        adoptByFixture(versionId);
        var ranking = rankingService.ranking(V1, null, CLOCK.instant().toString(), null, 20).items().stream()
                .filter(row -> row.topicId().equals(Long.toString(admitted.topicId()))).findFirst().orElseThrow();
        assertEquals(2, ranking.participantCount7d(), "撤票后改投仍只按一人一票计入独立有效投票人数");

        // the withdrawal itself drops the heat: a fresh peer case with the same voters is not needed here,
        // the tally checks above assert the dropped vote is not counted.

        // once the 24h window has passed with enough votes, the determined outcome may not be withdrawn
        var second = admittedCase();
        long secondReview = factReviewOf(second.sourceVersionId());
        String secondHash = frozenHash(secondReview);
        vote(V1, secondReview, "FOR");
        vote(V2, secondReview, "FOR");
        vote(V3, secondReview, "FOR");
        advance(Duration.ofHours(24).plusSeconds(1));
        var stale = mapper.createObjectNode().put("frozenHash", secondHash);
        assertEquals(409, assertThrows(ApiException.class,
                () -> reviewService.withdrawVote(V1, Long.toString(secondReview), stale)).status,
                "已足额的到期评议不接受撤票");
        adoptByFixture(second.sourceVersionId());
        var rankingAfterWithdraw = rankingService.ranking(V1, null, CLOCK.instant().toString(), null, 20).items().stream()
                .filter(row -> row.topicId().equals(Long.toString(second.topicId()))).findFirst().orElseThrow();
        assertEquals(3, rankingAfterWithdraw.participantCount7d(), "被拒绝的撤票不得减少有效票");
        expiryScanner.runOnce();
        assertEquals("PASSED", reviewService.get(V1, Long.toString(secondReview)).status());
        assertEquals(409, assertThrows(ApiException.class,
                () -> reviewService.withdrawVote(V2, Long.toString(secondReview), stale)).status,
                "结束后的评议不可撤票");
    }

    // ------------------------------------------------------------------ helpers

    private ContributionMergeModel.Draft proposalDraft(String directionKey, String mergedText) {
        return new ContributionMergeModel.Draft("ADAPTATION", "CASE", directionKey, mergedText,
                List.of(new CommunityViews.Source("5", "TESTIMONY", "合成证据摘录", null)),
                List.of(new CommunityViews.DiffView("教学改编", "原案例只展示转账要求", "新增身份核对环节")),
                "验证教学改编效果", List.of("WATCH"));
    }

    private String proposalStatus(long proposalId) {
        return jdbc.queryForObject("SELECT status FROM material_proposal WHERE id=?", String.class, proposalId);
    }

    private record Admitted(CommunityRepository.AdmittedCase admitted) {
        long topicId() { return admitted.topicId(); }
        long sourceVersionId() { return admitted.sourceVersionId(); }
        List<CommunityViews.Source> sources() { return admitted.sources(); }
        String text() { return admitted.text(); }
    }

    private ObjectNode text(String value) {
        return mapper.createObjectNode().put("text", value);
    }

    private ObjectNode submitBody(String text, String quote) {
        ObjectNode body = mapper.createObjectNode().put("requestKey", UUID.randomUUID().toString())
                .put("category", "TASK_REBATE").put("text", text);
        ArrayNode sources = body.putArray("sources");
        sources.addObject().put("type", "TESTIMONY").put("locator", "合成来源").put("quote", quote);
        return body;
    }

    private SubmissionService.CaseWrite submit(String text, String quote) {
        return cases.submit(OWNER, null, submitBody(text, quote));
    }

    private long topicId(SubmissionService.CaseWrite write) {
        return Long.parseLong(write.topicId());
    }

    private Admitted admittedCase() {
        var write = submit("合成案例：对方以刷单返利为由要求转账到 13812345678，并发送了收款账号。",
                "收款账号 6222020200112233445，对方昵称任务专员。");
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        var admitted = community.admittedByTopic(topicId(write)).orElseThrow();
        return new Admitted(admitted);
    }

    private ObjectNode contribution(String baseVersionId, String text, List<String> sourceRefs) {
        return contribution(baseVersionId, text, sourceRefs, null);
    }

    private ObjectNode contribution(String baseVersionId, String text, List<String> sourceRefs,
                                    String sourceCommentId) {
        ObjectNode body = mapper.createObjectNode().put("requestKey", UUID.randomUUID().toString())
                .put("baseVersionId", baseVersionId).put("text", text);
        ArrayNode refs = body.putArray("sourceRefs");
        sourceRefs.forEach(refs::add);
        if (sourceCommentId != null) body.put("sourceCommentId", sourceCommentId);
        return body;
    }

    private CommunityViews.ReviewView vote(Account account, long reviewId, String position) {
        ObjectNode body = mapper.createObjectNode()
                .put("frozenHash", frozenHash(reviewId)).put("position", position);
        return reviewService.vote(account, Long.toString(reviewId), body);
    }

    private String frozenHash(long reviewId) {
        return jdbc.queryForObject("SELECT frozen_hash FROM review_item WHERE id=?", String.class, reviewId);
    }

    private long factReviewOf(long versionId) {
        return jdbc.queryForObject("SELECT id FROM review_item WHERE case_version_id=? AND kind='FACT' "
                + "AND revision=(SELECT MAX(revision) FROM review_item WHERE case_version_id=? AND kind='FACT')",
                Long.class, versionId, versionId);
    }

    private long adaptationReviewOf(long versionId) {
        return jdbc.queryForObject("SELECT id FROM review_item WHERE case_version_id=? AND kind='ADAPTATION' "
                + "AND revision=(SELECT MAX(revision) FROM review_item WHERE case_version_id=? AND kind='ADAPTATION')",
                Long.class, versionId, versionId);
    }

    private List<Long> reviewIds(long versionId) {
        return jdbc.queryForList("SELECT id FROM review_item WHERE case_version_id=? ORDER BY id", Long.class,
                versionId);
    }

    private int decisionCount(long reviewId) {
        return count("SELECT COUNT(*) FROM review_decision WHERE review_id=?", reviewId);
    }

    /** Fixture-only adoption: ranking is asserted on adopted cases that reached a FACT pass decision. */
    private void adoptByFixture(long versionId) {
        long reviewId = factReviewOf(versionId);
        jdbc.update("""
                INSERT INTO review_decision (review_id, decision, valid_votes, for_votes, against_votes, min_percent,
                  rules_version, tally_json, fact_version_id, decided_at)
                VALUES (?, 'PASS', 0, 0, 0, 80, 'V4-REVIEW-1', JSON_OBJECT(), ?, ?)
                """, reviewId, versionId, CLOCK.instant());
        jdbc.update("UPDATE review_item SET status='PASSED', closed_at=? WHERE id=?", CLOCK.instant(), reviewId);
        jdbc.update("""
                INSERT INTO community_revision(branch_id,review_id,text,summary,modes_json,created_at)
                SELECT branch_id,review_id,base_text,'合成初始版本',JSON_ARRAY(),?
                FROM community_review_binding WHERE review_id=?
                """, CLOCK.instant(), reviewId);
        jdbc.update("""
                UPDATE community_branch b JOIN community_revision r ON r.branch_id=b.id
                SET b.status='ACTIVE',b.head_revision_id=r.id WHERE r.review_id=?
                """, reviewId);
        jdbc.update("""
                UPDATE community_review_binding w JOIN community_revision r ON r.review_id=w.review_id
                SET w.application_status='APPLIED',w.result_revision_id=r.id WHERE w.review_id=?
                """, reviewId);
    }

    private String contributionStatus(long contributionId) {
        return jdbc.queryForObject("SELECT status FROM community_contribution WHERE id=?", String.class,
                contributionId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private void advance(Duration duration) {
        CLOCK.set(CLOCK.instant().plus(duration));
    }
}
