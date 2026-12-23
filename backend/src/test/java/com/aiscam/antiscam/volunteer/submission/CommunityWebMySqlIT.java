package com.aiscam.antiscam.volunteer.submission;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.chat.ChatAudio;
import com.aiscam.antiscam.community.CommunityAdmissionScanner;
import com.aiscam.antiscam.community.CommunityConfig;
import com.aiscam.antiscam.community.CommunityViews;
import com.aiscam.antiscam.community.ContributionMergeExecutor;
import com.aiscam.antiscam.community.ContributionMergeModel;
import com.aiscam.antiscam.community.ReviewExpiryScanner;
import com.aiscam.antiscam.community.ReviewService;
import com.aiscam.antiscam.simulation.engine.SimulationOrchestrator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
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
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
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
@Testcontainers // Keep MySQL alive until the Spring context closes.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "app.simulation.llm.provider=scripted", "app.simulation.tts.provider=silent",
        "app.security.session-cookie-secure=false", "app.v4.case-check.worker-enabled=false",
        "app.v4.community.worker-enabled=false", "app.v4.transcription.worker-enabled=false",
        "app.v4.case-check.retry-backoff-seconds=1", "app.v4.community.merge-backoff-seconds=0"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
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
        /** Workers are driven explicitly; wall-clock workers must not recover the fixed-clock test leases. */
        @Bean
        static org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor manualScheduling() {
            return new org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor() {
                @Override
                public void postProcessBeanDefinitionRegistry(org.springframework.beans.factory.support.BeanDefinitionRegistry registry) {
                    String name = "org.springframework.context.annotation.internalScheduledAnnotationProcessor";
                    if (registry.containsBeanDefinition(name)) registry.removeBeanDefinition(name);
                }
                @Override
                public void postProcessBeanFactory(org.springframework.beans.factory.config.ConfigurableListableBeanFactory factory) {}
            };
        }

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
    @MockitoBean SimulationOrchestrator orchestrator;
    @MockitoBean ChatAudio chatAudio;

    private long ownerId;
    private long voterBId;
    private long voterCId;
    private long voterDId;
    private long outsiderId;

    @BeforeEach
    void seed() {
        CLOCK.set(BASE);
        jdbc.execute("SET FOREIGN_KEY_CHECKS=0");
        for (String table : new String[]{"simulation_session", "community_review_notice", "community_case_publication", "community_review_context",
                "community_proposal_relation", "proposal_contribution", "community_review_binding", "community_contribution_context", "community_revision", "community_branch",
                "community_contribution_assessment", "community_case_outcome", "review_decision", "review_vote", "review_item", "material_proposal",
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

    @Test
    void adminCanResetAndRemoveOrdinaryUserWithoutLosingCommunityRecords() throws Exception {
        Session owner = login("webowner"), voter = login("webvoterB");
        long topic = admit(owner, "合成案例：兼职群里有人提出小额返利。", "合成来源");
        confirmInitial(topic, owner, voter, login("webvoterC"));
        String base = "/anti.scam/v1";
        String accountPath = base + "/admin/users/" + ownerId;
        String nextPassword = "NewSynthetic!2026";
        var password = Map.of("password", nextPassword, "confirmPassword", nextPassword);
        send(voter, HttpMethod.PUT, accountPath + "/password", password, 401);
        send(voter, HttpMethod.DELETE, accountPath, null, 401);

        long adminId = user("webadmin", "ADMIN");
        Session admin = new Session();
        mockMvc.perform(request(HttpMethod.POST, base + "/auth/login").session(admin.http)
                        .header("X-Login-Role", "ADMIN").with(csrf().asHeader()).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(Map.of("username", "webadmin", "password", PASSWORD))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        send(admin, HttpMethod.DELETE, base + "/admin/users/" + adminId, null, 404);
        send(admin, HttpMethod.PUT, accountPath + "/password",
                Map.of("password", nextPassword, "confirmPassword", "Different!2026"), 400);
        send(admin, HttpMethod.PUT, accountPath + "/password", password, 200);
        get(owner, base + "/auth/me", 401);
        send(new Session(), HttpMethod.POST, base + "/auth/login", Map.of("username", "webowner", "password", PASSWORD), 401);

        Session signedBackIn = new Session();
        var account = send(signedBackIn, HttpMethod.POST, base + "/auth/login",
                Map.of("username", "webowner", "password", nextPassword), 200);
        assertFalse(account.has("authVersion"));
        get(signedBackIn, base + "/auth/me", 200);
        send(admin, HttpMethod.DELETE, accountPath, null, 200);
        send(admin, HttpMethod.DELETE, accountPath, null, 200);
        get(signedBackIn, base + "/auth/me", 401);
        send(new Session(), HttpMethod.POST, base + "/auth/login", Map.of("username", "webowner", "password", nextPassword), 401);
        assertTrue(get(admin, base + "/admin/users?query=webowner", 200).path("items").isEmpty());
        assertEquals("SUSPENDED", jdbc.queryForObject("SELECT status FROM volunteer_membership WHERE user_id=?", String.class, ownerId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM case_topic WHERE id=?", Integer.class, topic));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM review_vote WHERE voter_id=?", Integer.class, ownerId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_event WHERE action='USER_REMOVED' AND object_ref=?",
                Integer.class, "sys_user:" + ownerId));
    }

    @Test
    void anInitialVoteMakesTheCasePlayableWithoutReplacingTheBuiltInScenarios() throws Exception {
        Session owner = login("webowner"), second = login("webvoterB"), third = login("webvoterC");
        Session reader = login("weboutsider");
        var original = get(reader, "/anti.scam/v1/scenarios", 200);
        long topic = admit(owner, "有人在兼职群以任务返利为由联系当事人。对方要求预付费用。", "合成来源");
        String catalog = "/anti.scam/v1/community-experiences?topicId=" + topic;
        assertTrue(get(reader, catalog, 200).isEmpty());
        confirmInitial(topic, owner, second, third);

        var experience = get(reader, catalog, 200).get(0);
        assertTrue(experience.path("modes").toString().contains("WATCH"));
        assertTrue(experience.path("modes").toString().contains("REVERSE"));
        assertEquals(original, get(reader, "/anti.scam/v1/scenarios", 200));
        String id = experience.path("id").asText();
        String scenario = experience.path("scenarioId").asText();
        String scammer = get(reader, "/anti.scam/v1/scammer-profiles", 200).path("items").get(0).path("id").asText();
        String victim = get(reader, "/anti.scam/v1/victim-profiles", 200).path("items").get(0).path("id").asText();
        var start = mapper.createObjectNode().put("startRequestId", UUID.randomUUID().toString()).put("scenarioId", scenario)
                .put("scammerProfileId", scammer).put("victimProfileId", victim).put("mode", "REVERSE")
                .put("communityExperienceId", id);
        var state = send(reader, HttpMethod.POST, "/anti.scam/v1/simulations", start, 201);
        var chosen = state.path("configuration").path("scenario");
        assertEquals(experience.path("title").asText(), chosen.path("name").asText());
        assertTrue(chosen.path("description").asText().contains("兼职群"));
        assertEquals(state.path("sessionId"), send(reader, HttpMethod.POST, "/anti.scam/v1/simulations", start, 200).path("sessionId"));
        var watchStart = start.deepCopy().put("startRequestId", UUID.randomUUID().toString()).put("mode", "WATCH");
        var communityWatch = send(third, HttpMethod.POST, "/anti.scam/v1/simulations", watchStart, 201);
        assertEquals(chosen, communityWatch.path("configuration").path("scenario"));
        assertTrue(jdbc.queryForObject("SELECT scenario_snapshot FROM simulation_session WHERE id=?", String.class,
                communityWatch.path("sessionId").asText()).contains("对方要求预付费用"));
        start.remove("communityExperienceId");
        send(reader, HttpMethod.POST, "/anti.scam/v1/simulations", start, 409);
        start.put("startRequestId", UUID.randomUUID().toString()).put("mode", "WATCH");
        var legacy = send(second, HttpMethod.POST, "/anti.scam/v1/simulations", start, 201);
        assertEquals(original.get(0).path("name"), legacy.path("configuration").path("scenario").path("name"));

        jdbc.update("UPDATE community_case SET status='RESTRICTED' WHERE topic_id=?", topic);
        assertTrue(get(reader, catalog, 200).isEmpty());
        get(reader, "/anti.scam/v1/community-experiences/" + id, 404);
        assertEquals(chosen, get(reader, "/anti.scam/v1/simulations/" + state.path("sessionId").asText(), 200)
                .path("configuration").path("scenario"));
    }

    @Test
    void administratorDemosCanUseAdmittedAndReviewedCasesInTheirOwnSession() throws Exception {
        Session owner = login("webowner");
        user("webadmin", "ADMIN");
        Session admin = login("webadmin");
        long topic = admit(owner, "合成案例：收到陌生联络后，当事人通过官方渠道核实身份。", "合成来源");
        String base = "/anti.scam/v1";
        String adminExperiences = base + "/admin/community-experiences";
        String demoCatalog = adminExperiences + "?topicId=" + topic;
        String userCatalog = base + "/community-experiences?topicId=" + topic;
        get(owner, demoCatalog, 401);
        get(admin, userCatalog, 401);
        assertTrue(get(owner, userCatalog, 200).isEmpty());

        var admitted = get(admin, demoCatalog, 200).get(0);
        String admittedId = admitted.path("id").asText();
        assertTrue(admittedId.startsWith("admitted:"));
        assertEquals(admitted, get(admin, adminExperiences + "/" + admittedId, 200));
        String adminContent = base + "/admin/demo/content";
        var scammer = get(admin, adminContent + "/scammer-profiles", 200).path("items").get(0);
        var victim = get(admin, adminContent + "/victim-profiles", 200).path("items").get(0);
        mockMvc.perform(request(HttpMethod.GET, adminContent + "/avatars/" + scammer.path("avatar").path("key").asText())
                .session(admin.http)).andExpect(status().isOk());
        get(admin, base + "/admin/simulations/reverse/catalog", 200);
        String simulations = base + "/admin/simulations";
        var request = mapper.createObjectNode().put("startRequestId", UUID.randomUUID().toString())
                .put("scenarioId", admitted.path("scenarioId").asText())
                .put("scammerProfileId", scammer.path("id").asText()).put("victimProfileId", victim.path("id").asText())
                .put("communityExperienceId", admittedId).put("mode", "WATCH");
        send(owner, HttpMethod.POST, base + "/simulations", request, 400);
        var watch = send(admin, HttpMethod.POST, simulations, request, 201);
        String watchPath = simulations + "/" + watch.path("sessionId").asText();
        assertEquals(admitted.path("title"), watch.path("configuration").path("scenario").path("name"));
        assertEquals("ADMIN_TEST", get(admin, watchPath, 200).path("intervention").path("interventionMode").asText());
        get(owner, base + "/simulations/" + watch.path("sessionId").asText(), 404);
        send(admin, HttpMethod.POST, watchPath + "/exit", Map.of("reason", "NAVIGATION"), 200);

        confirmInitial(topic, owner, login("webvoterB"), login("webvoterC"));
        var reviewed = get(admin, demoCatalog, 200);
        assertEquals(1, reviewed.size());
        assertEquals(get(owner, userCatalog, 200), reviewed);
        get(admin, adminExperiences + "/" + admittedId, 404);
        request.put("communityExperienceId", reviewed.get(0).path("id").asText()).put("mode", "REVERSE")
                .put("stageRole", "虚构联络人").put("startRequestId", UUID.randomUUID().toString());
        var reverse = send(admin, HttpMethod.POST, simulations, request, 201);
        assertEquals(reviewed.get(0).path("title"), reverse.path("configuration").path("scenario").path("name"));
        assertTrue(reverse.hasNonNull("reverse"));
        assertEquals(reverse.path("sessionId"), get(admin, simulations + "/" + reverse.path("sessionId").asText(), 200).path("sessionId"));
    }

    @Test
    void aLegacyVotePublishesToTheExperienceCatalogAndAnExistingPublicationCanBeBackfilled() throws Exception {
        Session owner = login("webowner"), second = login("webvoterB"), third = login("webvoterC");
        Session reader = login("weboutsider");
        var submitted = submitBody("合成案例：收到了一条保健品销售通知，随后核对联系人的身份。", "合成材料")
                .put("category", "假冒医疗人员推销保健品诈骗");
        long topic = send(owner, HttpMethod.POST, "/anti.scam/v1/cases", submitted, 201).path("topicId").asLong();
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        String path = "/anti.scam/v1/cases/" + topic;
        var initial = get(owner, path + "/reviews", 200).path("items").get(0);
        cast(initial, owner, "FOR");
        String context = "合成候选：收到了一条保健品销售通知，通过官方渠道核对联系人的身份。";
        Mockito.doReturn(List.of(new ContributionMergeModel.Draft("FACT", "CASE", "identity",
                context, List.of(), List.of(new CommunityViews.DiffView("案例正文", "核对联系人的身份", "通过官方渠道核对联系人的身份")),
                "记录核对渠道", List.of()))).when(mergeModel).merge(any());
        var contribution = send(owner, HttpMethod.POST, path + "/contributions",
                Map.of("baseVersionId", initial.path("versionId").asText(), "text", "补充通过官方渠道核对身份。",
                        "requestKey", UUID.randomUUID().toString()), 202);
        jdbc.update("DELETE FROM community_contribution_context WHERE contribution_id=?", contribution.path("contributionId").asLong());
        mergeExecutor.runOnce();
        var legacy = get(owner, path + "/reviews", 200).path("items").get(0);
        long reviewId = legacy.path("reviewId").asLong();
        assertNotEquals(initial.path("reviewId"), legacy.path("reviewId"));
        assertEquals(0, count("SELECT COUNT(*) FROM community_review_binding WHERE review_id=?", reviewId));
        for (Session voter : List.of(owner, second, third)) cast(legacy, voter, "FOR");
        CLOCK.advance(Duration.ofHours(24));
        expiryScanner.runOnce();
        String catalog = "/anti.scam/v1/community-experiences?topicId=" + topic;
        var published = get(reader, catalog, 200).get(0);
        assertEquals("APPLIED", get(owner, "/anti.scam/v1/reviews/" + reviewId, 200).path("applicationStatus").asText());
        assertEquals("OPEN", get(owner, "/anti.scam/v1/reviews/" + initial.path("reviewId").asText(), 200).path("status").asText());
        assertEquals(mapper.valueToTree(List.of("REVERSE")), published.path("modes"));

        jdbc.update("UPDATE community_branch SET status='DRAFT',head_revision_id=NULL WHERE main_topic_id=?", topic);
        jdbc.update("DELETE FROM community_review_binding WHERE review_id=?", reviewId);
        jdbc.update("DELETE FROM community_revision WHERE review_id=?", reviewId);
        assertTrue(get(reader, catalog, 200).isEmpty());
        var migration = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V86__link_legacy_community_publications.sql"));
        migration.execute(jdbc.getDataSource());
        var recovered = get(reader, catalog, 200).get(0);
        migration.execute(jdbc.getDataSource());
        assertEquals(recovered, get(reader, catalog, 200).get(0));
        assertEquals(published.path("introduction"), recovered.path("introduction"));
        assertEquals(1, count("SELECT COUNT(*) FROM community_revision WHERE review_id=?", reviewId));
        assertEquals(3, count("SELECT COUNT(*) FROM review_vote WHERE review_id=? AND position='FOR'", reviewId));
        assertEquals(1, get(owner, "/anti.scam/v1/reviews/" + initial.path("reviewId").asText(), 200).path("forCount").asInt());

        String scammer = get(reader, "/anti.scam/v1/scammer-profiles", 200).path("items").get(0).path("id").asText();
        String victim = get(reader, "/anti.scam/v1/victim-profiles", 200).path("items").get(0).path("id").asText();
        var start = mapper.createObjectNode().put("startRequestId", UUID.randomUUID().toString())
                .put("scenarioId", recovered.path("scenarioId").asText())
                .put("scammerProfileId", scammer).put("victimProfileId", victim)
                .put("communityExperienceId", recovered.path("id").asText()).put("mode", "WATCH");
        send(reader, HttpMethod.POST, "/anti.scam/v1/simulations", start, 422);
        start.put("mode", "REVERSE").put("startRequestId", UUID.randomUUID().toString());
        var simulation = send(reader, HttpMethod.POST, "/anti.scam/v1/simulations", start, 201);
        assertEquals(recovered.path("title"), simulation.path("configuration").path("scenario").path("name"));
    }

    @Test
    void aCustomCategoryPublishesAsReverseWithoutBorrowingUnrelatedWatchRules() throws Exception {
        Session owner = login("webowner"), reader = login("weboutsider");
        var body = submitBody("有人接到自称客服的退款通知。随后通过官方渠道核实订单。", "合成材料")
                .put("category", "冒充客服退款诈骗");
        long topic = Long.parseLong(send(owner, HttpMethod.POST, "/anti.scam/v1/cases", body, 201).path("topicId").asText());
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        confirmInitial(topic, owner, login("webvoterB"), login("webvoterC"));
        var item = get(reader, "/anti.scam/v1/community-experiences?topicId=" + topic, 200).get(0);
        assertEquals(1, item.path("modes").size());
        assertEquals("REVERSE", item.path("modes").get(0).asText());
        assertTrue(item.path("title").asText().contains("冒充客服退款诈骗"));
        assertTrue(item.path("introduction").asText().contains("退款通知"));
    }

    @Test
    void adminManagesOnlyApprovedCommunityModesAndBothCatalogsFindPartialTitles() throws Exception {
        Session owner = login("webowner");
        user("webadmin", "ADMIN");
        Session admin = login("webadmin");
        String title = "假冒中医专家推销保健品诈骗";
        var body = submitBody("有人冒用专家身份推销保健品。接到推销后先通过官方渠道核实身份。", "合成案例材料")
                .put("category", "保健品诈骗");
        long topic = send(owner, HttpMethod.POST, "/anti.scam/v1/cases", body, 201).path("topicId").asLong();
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        confirmInitial(topic, owner, login("webvoterB"), login("webvoterC"));
        jdbc.update("UPDATE community_case SET approved_title=?, approved_title_version_id=source_version_id WHERE topic_id=?", title, topic);

        String managedPath = "/anti.scam/v1/admin/scenarios/community";
        get(owner, managedPath, 401);
        var managed = get(admin, managedPath, 200).get(0);
        assertEquals(title, managed.path("title").asText());
        assertEquals("[\"REVERSE\"]", managed.path("approvedModes").toString());
        String modesPath = managedPath + "/" + managed.path("branchId").asText() + "/modes/";
        send(admin, HttpMethod.PUT, modesPath + "WATCH", Map.of("enabled", true), 422);

        String catalog = "/anti.scam/v1/community-experiences?topicId=" + topic;
        String experienceId = get(owner, catalog, 200).get(0).path("id").asText();
        assertTrue(send(admin, HttpMethod.PUT, modesPath + "REVERSE", Map.of("enabled", false), 200)
                .path("enabledModes").isEmpty());
        assertTrue(get(owner, catalog, 200).isEmpty());
        get(owner, "/anti.scam/v1/community-experiences/" + experienceId, 404);
        assertEquals("[\"REVERSE\"]", send(admin, HttpMethod.PUT, modesPath + "REVERSE", Map.of("enabled", true), 200)
                .path("enabledModes").toString());
        assertEquals(experienceId, get(owner, catalog, 200).get(0).path("id").asText());

        for (String term : List.of("假冒中医", "中")) {
            // MockMvc builds a URI template, so provide the literal keyword as a request parameter.
            var userFeed = mockMvc.perform(request(HttpMethod.GET, "/anti.scam/v1/community/cases").session(owner.http)
                    .param("search", term)).andExpect(status().isOk()).andReturn();
            var userItems = mapper.readTree(userFeed.getResponse().getContentAsByteArray()).path("data").path("items");
            assertTrue(hasTopic(userItems, topic));
            var records = mockMvc.perform(request(HttpMethod.GET, "/anti.scam/v1/admin/community/records").session(admin.http)
                    .param("section", "cases").param("search", term)).andExpect(status().isOk()).andReturn();
            assertTrue(hasTopic(mapper.readTree(records.getResponse().getContentAsByteArray()).path("data"), topic));
            var ranking = mockMvc.perform(request(HttpMethod.GET, "/anti.scam/v1/admin/community/ranking").session(admin.http)
                    .param("search", term)).andExpect(status().isOk()).andReturn();
            assertTrue(hasTopic(mapper.readTree(ranking.getResponse().getContentAsByteArray()).path("data").path("items"), topic));
        }
        assertEquals("[\"保健品诈骗\"]", get(owner, "/anti.scam/v1/community/case-types", 200).toString());
        assertEquals("[\"保健品诈骗\"]", get(admin, "/anti.scam/v1/admin/community/case-types", 200).toString());
    }

    // ------------------------------------------------------------------ web acceptance

    @Test
    void personalProposalsBranchesVotesAndNoticesIdentifyTheirCase() throws Exception {
        Session owner = login("webowner"), other = login("webvoterB");
        long topic = admit(owner, "合成案例：对方以返利为由要求付款。", "合成来源");
        String path = "/anti.scam/v1/cases/" + topic;
        var review = get(owner,path+"/reviews",200).path("items").get(0);
        String version = review.path("versionId").asText();
        cast(review,owner,"FOR");
        send(owner,HttpMethod.POST,path+"/contributions",Map.of("baseVersionId",version,
                "text","建议补充核对材料的过程。","requestKey",UUID.randomUUID().toString()),202);

        String activity = "/anti.scam/v1/me/activity?kind=";
        var unnamed = get(owner,activity+"CONTRIBUTION",200).path("items").get(0);
        assertEquals(Long.toString(topic),unnamed.path("topicId").asText());
        assertEquals("TASK_REBATE",unnamed.path("caseCategory").asText());
        assertFalse(unnamed.has("caseTitle"));
        var unnamedVote = get(owner,activity+"REVIEW",200).path("items").get(0);
        assertEquals(review.path("reviewId").asText(),unnamedVote.path("targetId").asText());
        assertEquals(Long.toString(topic),unnamedVote.path("topicId").asText());
        assertEquals("TASK_REBATE",unnamedVote.path("caseCategory").asText());
        assertFalse(unnamedVote.has("caseTitle"));
        var unnamedNotice = get(owner,"/anti.scam/v1/community/notices",200).path("items").get(0);
        assertEquals("TASK_REBATE",unnamedNotice.path("caseCategory").asText());
        assertFalse(unnamedNotice.has("caseTitle"));

        jdbc.update("""
                UPDATE community_case SET approved_title=?,approved_title_version_id=source_version_id WHERE topic_id=?
                """, "虚假返利任务要求垫付", topic);
        for (String kind : List.of("CONTRIBUTION","BRANCH","REVIEW")) {
            var row = get(owner,activity+kind,200).path("items").get(0);
            assertEquals(Long.toString(topic),row.path("topicId").asText());
            assertEquals("虚假返利任务要求垫付",row.path("caseTitle").asText());
            assertEquals(0,get(other,activity+kind,200).path("items").size());
        }
        var notice = get(owner,"/anti.scam/v1/community/notices",200).path("items").get(0);
        assertEquals(Long.toString(topic),notice.path("topicId").asText());
        assertEquals("虚假返利任务要求垫付",notice.path("caseTitle").asText());

        String ranking = "/anti.scam/v1/community/ranking";
        assertTrue(get(owner,ranking,200).path("items").isEmpty());
        cast(review,other,"FOR");
        cast(review,login("webvoterC"),"FOR");
        CLOCK.advance(Duration.ofHours(24));
        expiryScanner.runOnce();
        var ranked = get(owner,ranking,200).path("items").get(0);
        assertEquals(Long.toString(topic),ranked.path("topicId").asText());
        assertEquals(3,ranked.path("participantCount7d").asInt());
    }

    @Test
    void independentForksUseSixtyPercentWithoutMovingTheParentAndLaterEditsUseEighty() throws Exception {
        Session owner = login("webowner"), b = login("webvoterB"), c = login("webvoterC"), d = login("webvoterD");
        long topic = admit(owner, "合成案例：对方以返利为由要求付款。\n受害者先核对对方身份。", "合成依据");
        String path = "/anti.scam/v1/cases/" + topic;
        var initial = get(owner,path+"/reviews",200).path("items").get(0);
        assertEquals("INITIAL",initial.path("action").asText());
        assertEquals(0,initial.path("diff").size());
        assertFalse(initial.hasNonNull("assessment"));
        cast(initial, owner, "FOR"); cast(initial, b, "FOR");
        CLOCK.advance(Duration.ofHours(24));
        expiryScanner.runOnce();
        assertEquals("OPEN",get(owner,"/anti.scam/v1/reviews/"+initial.path("reviewId").asText(),200).path("status").asText());
        cast(initial,c,"FOR");
        var main = get(owner,path+"/branches",200).path("items").get(0);
        String parent = main.path("headRevisionId").asText();
        assertFalse(parent.isBlank());
        String branch = main.path("branchId").asText();
        String version = initial.path("versionId").asText();
        Mockito.doAnswer(call -> {
            ContributionMergeModel.Input input = call.getArgument(0);
            return List.of(new ContributionMergeModel.Draft("ADAPTATION", "CASE", "teaching", input.contributionText(),
                    List.of(), List.of(new CommunityViews.DiffView("教学环节", input.caseText(), input.contributionText())),
                    "保留独立演绎方向", List.of("WATCH")));
        }).when(mergeModel).merge(any());
        String alternativeId = null;
        for (String text : List.of("合成教学情景：先向子女求证。", "合成教学情景：独居者先向社区求证。")) {
            var result = send(owner,HttpMethod.POST,path+"/contributions",Map.of("baseVersionId",version,"branchId",branch,
                    "baseRevisionId",parent,"intent","AMEND","text",text,"requestKey",UUID.randomUUID().toString()),202);
            alternativeId = result.path("contributionId").asText();
        }
        mergeExecutor.runOnce();
        var alternative = get(owner,"/anti.scam/v1/contributions/"+alternativeId,200);
        assertEquals(1,alternative.path("relatedIds").size());
        assertTrue(alternative.path("processingNote").asText().contains("独立分支"));
        assertEquals(1, get(owner,path+"/branches",200).path("items").size());
        for (String text : List.of("合成情景：志愿者先向家人求证再作判断。", "合成情景：志愿者向平台客服核对身份。")) {
            send(owner,HttpMethod.POST,path+"/contributions",Map.of("baseVersionId",version,"branchId",branch,
                    "baseRevisionId",parent,"intent","FORK","title",text,"text",text,"requestKey",UUID.randomUUID().toString()),202);
        }
        mergeExecutor.runOnce();
        List<JsonNode> forks = new ArrayList<>();
        for (JsonNode review : get(owner,path+"/reviews",200).path("items")) {
            if ("FORK".equals(review.path("action").asText())) forks.add(review);
        }
        assertEquals(2,forks.size());
        for (JsonNode fork : forks) {
            assertEquals(60,fork.path("minPercent").asInt());
            cast(fork,owner,"FOR"); cast(fork,b,"FOR"); cast(fork,c,"AGAINST");
        }
        CLOCK.advance(Duration.ofHours(24)); expiryScanner.runOnce();
        var independent = get(owner,path+"/branches",200).path("items");
        assertEquals(3,independent.size());
        assertEquals(parent,independent.get(0).path("headRevisionId").asText());
        assertEquals("ACTIVE",independent.get(1).path("status").asText());
        assertEquals("ACTIVE",independent.get(2).path("status").asText());
        var child = independent.get(1);
        var proposed = send(owner,HttpMethod.POST,path+"/contributions",Map.of("baseVersionId",version,
                "branchId",child.path("branchId").asText(),"baseRevisionId",child.path("headRevisionId").asText(),
                "intent","AMEND","text","合成情景：增加核对实际付款记录。","requestKey",UUID.randomUUID().toString()),202);
        mergeExecutor.runOnce();
        var detail = get(owner,"/anti.scam/v1/contributions/"+proposed.path("contributionId").asText(),200);
        String reviewId = detail.path("reviewIds").get(0).asText();
        var amend = get(owner,"/anti.scam/v1/reviews/"+reviewId,200);
        assertEquals(80,amend.path("minPercent").asInt());
        cast(amend,owner,"FOR"); cast(amend,b,"FOR"); cast(amend,c,"FOR"); cast(amend,d,"AGAINST");
        CLOCK.advance(Duration.ofHours(24)); expiryScanner.runOnce();
        assertEquals("REJECTED",get(owner,"/anti.scam/v1/reviews/"+reviewId,200).path("status").asText());
    }

    private void cast(JsonNode review, Session voter, String position) throws Exception {
        send(voter,HttpMethod.PUT,"/anti.scam/v1/reviews/"+review.path("reviewId").asText()+"/vote",
                Map.of("frozenHash",review.path("frozenHash").asText(),"position",position),200);
    }

    @Test
    void sameCategoryEditsStayOpenAndApplyOnlyCompatibleFrozenDifferences() throws Exception {
        Session owner = login("webowner"), b = login("webvoterB"), c = login("webvoterC");
        String original = "合成案例：案发于八月。\n付款总额为五百元。";
        String path = "/anti.scam/v1/cases/" + admit(owner, original, "合成证据");
        var initial = get(owner,path+"/reviews",200).path("items").get(0);
        for (Session voter : List.of(owner,b,c)) cast(initial,voter,"FOR");
        CLOCK.advance(Duration.ofHours(24)); expiryScanner.runOnce();
        var main = get(owner,path+"/branches",200).path("items").get(0);
        String base = main.path("headRevisionId").asText();
        Mockito.doAnswer(call -> {
            ContributionMergeModel.Input input = call.getArgument(0);
            return List.of(new ContributionMergeModel.Draft("FACT","CASE","wording",input.contributionText(),List.of(),
                    List.of(new CommunityViews.DiffView("案例正文",input.caseText(),input.contributionText())),
                    "测试修改",List.of()));
        }).when(mergeModel).merge(any());
        for (String text : List.of(original.replace("八月","七月"), original.replace("五百","六百"),
                original.replace("八月","九月"))) {
            send(owner,HttpMethod.POST,path+"/contributions",Map.of("baseVersionId",initial.path("versionId").asText(),
                    "branchId",main.path("branchId").asText(),"baseRevisionId",base,"intent","AMEND",
                    "text",text,"requestKey",UUID.randomUUID().toString()),202);
        }
        mergeExecutor.runOnce();
        List<JsonNode> amendments = new ArrayList<>();
        for (JsonNode item : get(owner,path+"/reviews",200).path("items")) {
            if ("AMEND".equals(item.path("action").asText())) amendments.add(item);
        }
        assertEquals(3,amendments.size());
        assertTrue(amendments.stream().allMatch(item -> "OPEN".equals(item.path("status").asText())));
        for (JsonNode item : amendments) {
            for (Session voter : List.of(owner,b,c)) cast(item,voter,"FOR");
        }
        CLOCK.advance(Duration.ofHours(24)); expiryScanner.runOnce();
        var history = get(owner,"/anti.scam/v1/branches/"+main.path("branchId").asText()+"/revisions",200).path("items");
        assertEquals(3,history.size());
        assertEquals(original.replace("八月","七月").replace("五百","六百"),history.get(0).path("text").asText());
        var conflict = get(owner,"/anti.scam/v1/reviews/"+amendments.get(0).path("reviewId").asText(),200);
        assertEquals("PASSED",conflict.path("status").asText());
        assertEquals("REVIEW_REQUIRED",conflict.path("applicationStatus").asText());
        assertEquals(3,conflict.path("forCount").asInt());
    }

    @Test
    void invalidatingADecisiveVoteSuspendsTheVersionUntilAFreshBallotPasses() throws Exception {
        Session owner = login("webowner"), b = login("webvoterB"), c = login("webvoterC");
        user("webadmin", "ADMIN");
        Session admin = login("webadmin");
        String path = "/anti.scam/v1/cases/" + admit(owner, "合成案例：先核对原始付款记录。", "合成来源");
        confirmInitial(Long.parseLong(path.substring(path.lastIndexOf('/') + 1)),owner,b,c);
        var initial = get(owner,path+"/reviews",200).path("items").get(0);
        var main = get(owner,path+"/branches",200).path("items").get(0);
        String endpoint = "/anti.scam/v1/admin/community/reviews/"+initial.path("reviewId").asText()+"/votes/"+voterBId+"/invalidate";
        send(owner,HttpMethod.POST,endpoint,Map.of("reason","合成票据作废"),401);
        send(admin,HttpMethod.POST,endpoint,Map.of("reason","合成票据作废"),200);
        var suspended = get(owner,path+"/branches",200).path("items").get(0);
        assertEquals("SUSPENDED",suspended.path("status").asText());
        var repeated = get(owner,path+"/reviews",200).path("items").get(0);
        assertNotEquals(initial.path("reviewId"),repeated.path("reviewId"));
        assertEquals(0,repeated.path("forCount").asInt());
        var old = get(owner,"/anti.scam/v1/reviews/"+initial.path("reviewId").asText(),200);
        assertEquals(3,old.path("forCount").asInt());
        for (Session voter : List.of(owner,b,c)) cast(repeated,voter,"FOR");
        CLOCK.advance(Duration.ofHours(24)); expiryScanner.runOnce();
        var restored = get(owner,path+"/branches",200).path("items").get(0);
        assertEquals("ACTIVE",restored.path("status").asText());
        assertEquals(main.path("headRevisionId"),restored.path("headRevisionId"));
    }

    @Test
    void discussionReturnsAccountNamesAndKeepsVoicePlaybackWithinTheCase() throws Exception {
        Session owner = login("webowner"), other = login("webvoterB"), outsider = login("weboutsider");
        long topicId = admit(owner, "合成案例：先核对原始付款记录。", "合成来源");
        String discussion = "/anti.scam/v1/cases/" + topicId + "/comments";
        var text = send(owner, HttpMethod.POST, discussion, Map.of("text", "请核对收款账号。"), 201);
        assertEquals("webowner", text.path("authorUsername").asText());

        byte[] wav = {82, 73, 70, 70};
        when(chatAudio.decode(any())).thenReturn(new ChatAudio.Decoded(wav, 1200, "ab".repeat(32)));
        var upload = new MockMultipartFile("audio", "voice.webm", "audio/webm", new byte[]{1});
        String key = UUID.randomUUID().toString();
        var posted = mockMvc.perform(multipart(discussion + "/voice").file(upload).param("requestKey", key)
                .session(other.http).with(csrf().asHeader())).andReturn();
        assertEquals(201, posted.getResponse().getStatus());
        String commentId = mapper.readTree(posted.getResponse().getContentAsByteArray()).path("data").path("commentId").asText();
        var retry = mockMvc.perform(multipart(discussion + "/voice").file(upload).param("requestKey", key)
                .session(other.http).with(csrf().asHeader())).andReturn();
        assertEquals(201, retry.getResponse().getStatus());
        assertEquals(commentId, mapper.readTree(retry.getResponse().getContentAsByteArray()).path("data").path("commentId").asText());

        var items = get(owner, discussion, 200).path("items");
        assertEquals(2, items.size());
        assertEquals("webowner", items.get(1).path("authorUsername").asText());
        assertEquals("webvoterB", items.get(0).path("authorUsername").asText());
        assertEquals(1200, items.get(0).path("durationMs").asInt());
        assertEquals("", items.get(0).path("text").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM domain_job WHERE kind='COMMUNITY_MERGE'"));

        String playback = discussion + "/" + commentId + "/voice";
        var audio = mockMvc.perform(request(HttpMethod.GET, playback).session(owner.http)).andReturn().getResponse();
        assertEquals(200, audio.getStatus());
        assertEquals("audio/wav", audio.getContentType());
        assertArrayEquals(wav, audio.getContentAsByteArray());
        get(outsider, playback, 403);

        long anotherTopic = admit(owner, "另一条合成案例：核对转账说明。", "不同的合成来源");
        get(owner, "/anti.scam/v1/cases/" + anotherTopic + "/comments/" + commentId + "/voice", 404);
        jdbc.update("UPDATE community_comment SET status='HIDDEN' WHERE id=?", Long.parseLong(commentId));
        get(owner, playback, 404);
    }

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
        confirmInitial(topicId, owner, voterB, login("webvoterC"));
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
        JsonNode pendingHistory = get(voterB, "/anti.scam/v1/cases/" + topicId + "/contributions", 200);
        assertEquals(contributionBody.get("text"), pendingHistory.path("items").get(0).path("text").asText());
        assertEquals("QUEUED", pendingHistory.path("items").get(0).path("jobStatus").asText());
        JsonNode replay = send(voterB, HttpMethod.POST, "/anti.scam/v1/cases/" + topicId + "/contributions",
                contributionBody, 202);
        assertEquals(contributionId, Long.parseLong(replay.path("contributionId").asText()), "同键重放复用任务");
        assertEquals(1, count("SELECT COUNT(*) FROM community_contribution WHERE topic_id=?", topicId));
        send(voterB, HttpMethod.POST, "/anti.scam/v1/cases/" + topicId + "/contributions",
                Map.of("baseVersionId", Long.toString(versionId), "text", "换一个请求键但内容不同。",
                        "sourceRefs", List.of(sourceId), "requestKey", UUID.randomUUID().toString()), 202);
        mergeExecutor.runOnce();

        JsonNode mergedHistory = get(voterB, "/anti.scam/v1/cases/" + topicId + "/contributions", 200);
        assertEquals("SUCCEEDED", mergedHistory.path("items").get(0).path("status").asText());
        assertEquals(1, mergedHistory.path("items").get(0).path("reviewIds").size());
        assertEquals(1, mergedHistory.path("items").get(0).path("relatedIds").size(), "相同教学改编与依据复用原提议");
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
        String newUsername = "webnewuser";
        JsonNode registration = send(new Session(), HttpMethod.POST, "/anti.scam/v1/auth/register",
                Map.of("username", newUsername, "password", PASSWORD, "confirmPassword", PASSWORD), 201);
        assertEquals("USER", registration.path("account").path("role").asText());
        Session outsider = login(newUsername);
        assertEquals("USER", get(outsider, "/anti.scam/v1/auth/me", 200).path("role").asText());
        assertEquals("NONE", get(outsider, "/anti.scam/v1/me/membership", 200).path("status").asText());
        assertTrue(get(outsider, "/anti.scam/v1/me/activity?kind=SUBMISSION", 200).path("items").isEmpty());
        get(outsider, "/anti.scam/v1/community/cases", 403);
        get(outsider, "/anti.scam/v1/community/cases/" + topicId, 403);
        get(outsider, "/anti.scam/v1/cases/" + topicId + "/contributions", 403);
        send(outsider, HttpMethod.POST, "/anti.scam/v1/cases/" + topicId + "/comments",
                Map.of("text", "普通账户不能发表评论"), 403);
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

    @Test
    void adminCanReadWhoSubmittedTheCorrectionAndItsExactRedactedContext() throws Exception {
        Session owner = login("webowner");
        long topicId = admit(owner, "合成案例：对方要求联系 13812345678 并垫付任务资金。", "合成依据：账号 6222020200112233445。");
        JsonNode detail = get(owner, "/anti.scam/v1/community/cases/" + topicId, 200);
        String versionId = detail.path("versionId").asText();
        String sourceId = detail.path("sources").get(0).path("id").asText();
        Mockito.doReturn(List.of(new ContributionMergeModel.Draft("FACT", "CASE", "amount",
                "合成候选", List.of(), List.of(), "核对付款", List.of()))).when(mergeModel).merge(any());
        send(owner, HttpMethod.POST, "/anti.scam/v1/cases/" + topicId + "/contributions", Map.of(
                "baseVersionId", versionId, "text", "更正：第三次任务要求联系 13900003333 再垫付保证金。",
                "sourceRefs", List.of(sourceId), "requestKey", UUID.randomUUID().toString()), 202);
        mergeExecutor.runOnce();
        mergeExecutor.runOnce();
        mergeExecutor.runOnce();

        user("webadmin", "ADMIN");
        Session admin = new Session();
        mockMvc.perform(request(HttpMethod.POST, "/anti.scam/v1/auth/login")
                        .session(admin.http).header("X-Login-Role", "ADMIN").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(Map.of("username", "webadmin", "password", PASSWORD))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        JsonNode pending = get(admin, "/anti.scam/v1/admin/community/contributions/pending", 200);
        assertEquals(1, pending.size());
        JsonNode row = pending.get(0);
        assertEquals("webowner", row.path("authorName").asText());
        assertEquals(Long.toString(ownerId), row.path("authorId").asText());
        assertEquals(versionId, row.path("versionId").asText());
        assertTrue(row.path("caseText").asText().contains("138****5678"));
        assertEquals("更正：第三次任务要求联系 139****3333 再垫付保证金。", row.path("text").asText());
        assertEquals(1, row.path("sources").size());
        assertFalse(row.path("sources").toString().contains("6222020200112233445"));
        assertEquals("INVALID_MODEL_OUTPUT", row.path("errorCode").asText());
        assertTrue(row.path("retryable").asBoolean());
        assertTrue(row.hasNonNull("createdAt"));
        // User and administrator logins have separate session contexts.
        get(owner, "/anti.scam/v1/admin/community/contributions/pending", 401);

        send(owner, HttpMethod.POST, "/anti.scam/v1/cases/" + topicId + "/contributions", Map.of(
                "baseVersionId", versionId, "text", "我叫李四，住在幸福小区，请更正。",
                "sourceRefs", List.of(), "requestKey", UUID.randomUUID().toString()), 202);
        JsonNode unsafe = get(admin, "/anti.scam/v1/admin/community/contributions/pending", 200).get(0);
        assertEquals("该内容待安全复核，暂不展示", unsafe.path("text").asText());
        assertFalse(unsafe.path("retryable").asBoolean());
        assertFalse(unsafe.toString().contains("李四"));
    }

    @Test
    void correctionCreatesNoticesNewVotesAndPublishesOnlyAfterTheNewBallotPasses() throws Exception {
        Session owner = login("webowner");
        long topic = admit(owner, "合成案例：案发时间2025年12月1日，对方以返利要求付款。", "合成材料：日期存在争议。");
        Session b = login("webvoterB"), c = login("webvoterC"), d = login("webvoterD");
        confirmInitial(topic, owner, b, c);
        JsonNode detail = get(owner, "/anti.scam/v1/community/cases/" + topic, 200);
        String version = detail.path("versionId").asText();
        Mockito.doAnswer(call -> {
            ContributionMergeModel.Input input = call.getArgument(0);
            var assessment = new ContributionMergeModel.Assessment("CONFLICT", "修改日期与旧材料不同，需成员核实。",
                    List.of("确认案发日期而非报道日期。"), List.of(), false, input.baseReviewId() == null ? null : input.baseReviewId().toString());
            return List.of(new ContributionMergeModel.Draft("FACT", "CASE", "time", input.contributionText(), List.of(),
                    List.of(new CommunityViews.DiffView("时间", input.caseText(), input.contributionText())),
                    "日期修改，交由成员投票", List.of(), assessment));
        }).when(mergeModel).merge(any());
        String corrected = "合成案例：案发时间2025年12月2日，对方以返利要求付款。";
        var body = Map.of("baseVersionId",version,"text",corrected,"sourceRefs",List.of(),"requestKey",UUID.randomUUID().toString());
        send(owner,HttpMethod.POST,"/anti.scam/v1/cases/"+topic+"/contributions",body,202);
        send(owner,HttpMethod.POST,"/anti.scam/v1/cases/"+topic+"/contributions",body,202);
        mergeExecutor.runOnce(); mergeExecutor.runOnce();
        JsonNode review = get(owner,"/anti.scam/v1/cases/"+topic+"/reviews",200).path("items").get(0);
        String reviewId = review.path("reviewId").asText();
        assertEquals("OPEN",review.path("status").asText());
        assertEquals(0,review.path("forCount").asInt());
        assertTrue(review.path("diff").get(0).path("before").asText().contains("12月1日"));
        assertTrue(review.path("diff").get(0).path("after").asText().contains("12月2日"));
        assertEquals("CONFLICT",review.path("assessment").path("verification").asText());
        assertEquals(corrected,review.path("candidateText").asText());
        assertEquals(3,count("SELECT COUNT(*) FROM community_review_notice WHERE review_id=? AND kind='CANDIDATE'",Long.parseLong(reviewId)));
        assertFalse(get(owner,"/anti.scam/v1/community/cases/"+topic,200).hasNonNull("published"));

        JsonNode notice = get(b,"/anti.scam/v1/community/notices",200).path("items").get(0);
        assertEquals(reviewId,notice.path("reviewId").asText());
        send(c,HttpMethod.PUT,"/anti.scam/v1/community/notices/"+notice.path("noticeId").asText()+"/read",Map.of(),404);
        send(b,HttpMethod.PUT,"/anti.scam/v1/community/notices/"+notice.path("noticeId").asText()+"/read",Map.of(),200);
        var vote = Map.of("frozenHash",review.path("frozenHash").asText(),"position","FOR");
        for (Session session : List.of(b,c,d)) send(session,HttpMethod.PUT,"/anti.scam/v1/reviews/"+reviewId+"/vote",vote,200);
        assertFalse(get(owner,"/anti.scam/v1/community/cases/"+topic,200).hasNonNull("published"));
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1)); expiryScanner.runOnce();
        JsonNode published = get(owner,"/anti.scam/v1/community/cases/"+topic,200);
        assertEquals(corrected,published.path("published").path("text").asText());
        JsonNode feed = get(owner,"/anti.scam/v1/community/cases",200).path("items");
        assertEquals(corrected,feed.get(0).path("published").path("text").asText());
        assertTrue(published.path("text").asText().contains("12月1日"),"原准入快照不得被覆盖");
        assertEquals("PUBLISHED",get(owner,"/anti.scam/v1/reviews/"+reviewId,200).path("publicationStatus").asText());

        String second = corrected.replace("12月2日","12月3日");
        send(owner,HttpMethod.POST,"/anti.scam/v1/cases/"+topic+"/contributions",Map.of("baseVersionId",version,
                "text",second,"sourceRefs",List.of(),"requestKey",UUID.randomUUID().toString()),202);
        mergeExecutor.runOnce();
        JsonNode next = get(owner,"/anti.scam/v1/cases/"+topic+"/reviews",200).path("items").get(0);
        assertEquals(0,next.path("forCount").asInt(),"新候选不能继承旧票");
        assertTrue(next.path("diff").get(0).path("before").asText().contains("12月2日"),"连续纠错必须以最新发布文本为基础");
        assertEquals(Long.parseLong(reviewId),next.path("assessment").path("baseReviewId").asLong());
        assertTrue(next.path("assessment").path("baseReviewId").isTextual());
        var against = Map.of("frozenHash",next.path("frozenHash").asText(),"position","AGAINST");
        for (Session session : List.of(b,c,d)) send(session,HttpMethod.PUT,"/anti.scam/v1/reviews/"+next.path("reviewId").asText()+"/vote",against,200);
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1)); expiryScanner.runOnce();
        assertEquals("REJECTED",get(owner,"/anti.scam/v1/reviews/"+next.path("reviewId").asText(),200).path("status").asText());
        assertEquals(corrected,get(owner,"/anti.scam/v1/community/cases/"+topic,200).path("published").path("text").asText());
    }

    @Test
    void moderationRejectStopsTheJobWithoutProducingAReviewOrRetryLoop() throws Exception {
        Session owner = login("webowner");
        long topic = admit(owner,"合成案例：返利骗局要求付款。","合成材料。");
        String version = get(owner,"/anti.scam/v1/community/cases/"+topic,200).path("versionId").asText();
        int oldReviews = count("SELECT COUNT(*) FROM review_item");
        var actualModel = new com.aiscam.antiscam.community.LlmContributionMergeModel(
                request -> "{\"verdict\":\"REJECT\",\"reason\":\"包含明确的侮辱性攻击。\"}",mapper);
        Mockito.doAnswer(call -> actualModel.merge(call.getArgument(0))).when(mergeModel).merge(any());
        send(owner,HttpMethod.POST,"/anti.scam/v1/cases/"+topic+"/contributions",Map.of("baseVersionId",version,
                "text","合成待审核文本。","sourceRefs",List.of(),"requestKey",UUID.randomUUID().toString()),202);
        assertEquals(1,mergeExecutor.runOnce());
        assertEquals(0,mergeExecutor.runOnce());
        JsonNode contribution = get(owner,"/anti.scam/v1/cases/"+topic+"/contributions",200).path("items").get(0);
        assertEquals("FAILED",contribution.path("status").asText());
        assertEquals("CONTENT_REJECTED",contribution.path("errorCode").asText());
        assertTrue(contribution.path("processingNote").asText().contains("侮辱性攻击"));
        assertEquals(oldReviews,count("SELECT COUNT(*) FROM review_item"));
    }

    @Test
    void anOutdatedCandidateCannotOverwriteAnotherNewlyPublishedRevision() throws Exception {
        Session owner = login("webowner");
        long topic = admit(owner,"合成案例：12月1日对方要求垫付款项。","合成依据。");
        var voters = List.of(login("webvoterB"),login("webvoterC"),login("webvoterD"));
        confirmInitial(topic,owner,voters.get(0),voters.get(1));
        String version = get(owner,"/anti.scam/v1/community/cases/"+topic,200).path("versionId").asText();
        Mockito.doAnswer(call -> {
            ContributionMergeModel.Input input = call.getArgument(0);
            String direction = input.contributionText().contains("核实") ? "wording" : "timeline";
            return List.of(new ContributionMergeModel.Draft("FACT","CASE",direction,input.contributionText(),List.of(),
                    List.of(new CommunityViews.DiffView("案例正文",input.caseText(),input.contributionText())),"待集体投票",List.of(),
                    new ContributionMergeModel.Assessment("UNVERIFIED","需核对材料。",List.of(),List.of(),false,
                            input.baseReviewId() == null ? null : input.baseReviewId().toString())));
        }).when(mergeModel).merge(any());
        for (String text : List.of("合成案例：12月2日对方要求垫付款项。","合成案例：12月1日对方要求垫付款项，应先核实。")) {
            send(owner,HttpMethod.POST,"/anti.scam/v1/cases/"+topic+"/contributions",Map.of("baseVersionId",version,
                    "text",text,"sourceRefs",List.of(),"requestKey",UUID.randomUUID().toString()),202);
            mergeExecutor.runOnce();
        }
        JsonNode reviews = get(owner,"/anti.scam/v1/cases/"+topic+"/reviews",200).path("items");
        String wordingId = reviews.get(0).path("reviewId").asText();
        String dateId = reviews.get(1).path("reviewId").asText();
        for (JsonNode review : List.of(reviews.get(0),reviews.get(1))) {
            for (Session voter : voters) send(voter,HttpMethod.PUT,"/anti.scam/v1/reviews/"+review.path("reviewId").asText()+"/vote",
                    Map.of("frozenHash",review.path("frozenHash").asText(),"position","FOR"),200);
        }
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1));
        expiryScanner.runOnce();
        assertEquals("PUBLISHED",get(owner,"/anti.scam/v1/reviews/"+dateId,200).path("publicationStatus").asText());
        assertEquals("BLOCKED",get(owner,"/anti.scam/v1/reviews/"+wordingId,200).path("publicationStatus").asText());
        assertEquals(dateId,get(owner,"/anti.scam/v1/community/cases/"+topic,200).path("published").path("reviewId").asText());
        assertEquals(4,count("SELECT COUNT(*) FROM community_review_notice WHERE review_id=? AND kind='BASE_CHANGED'",Long.parseLong(wordingId)));
    }

    @Test
    void administratorCanReleaseHeldInputWithoutRepeatingTheSameModerationLoop() throws Exception {
        Session owner = login("webowner");
        long topic = admit(owner,"合成案例发生于12月1日，对方要求付款。","合成材料。");
        String version = get(owner,"/anti.scam/v1/community/cases/"+topic,200).path("versionId").asText();
        java.util.List<String> calls = new java.util.ArrayList<>();
        var actualModel = new com.aiscam.antiscam.community.LlmContributionMergeModel(request -> {
            calls.add(request.scriptKey());
            return request.scriptKey().equals("community-moderation")
                    ? "{\"verdict\":\"HOLD\",\"reason\":\"措辞是否具有攻击性需要复核。\"}"
                    : """
                    {"proposals":[{"kind":"FACT","scope":"CASE","directionKey":"timeline","evidenceRefs":[],
                    "diff":[{"field":"时间","before":"12月1日","after":"12月2日"}],"effect":"修正时间，交成员投票"}]}
                    """;
        },mapper);
        Mockito.doAnswer(call -> actualModel.merge(call.getArgument(0))).when(mergeModel).merge(any());
        var first = send(owner,HttpMethod.POST,"/anti.scam/v1/cases/"+topic+"/contributions",Map.of("baseVersionId",version,
                "text","请修正日期为12月2日。","sourceRefs",List.of(),"requestKey",UUID.randomUUID().toString()),202);
        mergeExecutor.runOnce();
        String contributionId = first.path("contributionId").asText();
        assertEquals("CONTENT_REVIEW_REQUIRED",get(owner,"/anti.scam/v1/cases/"+topic+"/contributions",200).path("items").get(0).path("errorCode").asText());
        user("webadmin","ADMIN");
        Session admin = new Session();
        mockMvc.perform(request(HttpMethod.POST,"/anti.scam/v1/auth/login").session(admin.http)
                .header("X-Login-Role","ADMIN").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(Map.of("username","webadmin","password",PASSWORD))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        String path = "/anti.scam/v1/admin/community/contributions/"+contributionId+"/moderation";
        send(admin,HttpMethod.POST,path,Map.of("decision","APPROVE","reason",""),422);
        send(admin,HttpMethod.POST,path,Map.of("decision","APPROVE","reason","属于正常案例讨论，允许交成员评议。"),200);
        send(admin,HttpMethod.POST,path,Map.of("decision","APPROVE","reason","重复点击。"),409);
        mergeExecutor.runOnce();
        assertEquals(List.of("community-moderation","community-merge"),calls,"放行后不能再次被同一轮内容审核拦住");
        JsonNode review = get(owner,"/anti.scam/v1/cases/"+topic+"/reviews",200).path("items").get(0);
        assertEquals("OPEN",review.path("status").asText());
        assertEquals(0,review.path("forCount").asInt());
        assertFalse(get(owner,"/anti.scam/v1/community/cases/"+topic,200).hasNonNull("published"));
        assertTrue(review.path("candidateText").asText().contains("12月2日"));

        var second = send(owner,HttpMethod.POST,"/anti.scam/v1/cases/"+topic+"/contributions",Map.of("baseVersionId",version,
                "text","另一条待复核的合成建议。","sourceRefs",List.of(),"requestKey",UUID.randomUUID().toString()),202);
        mergeExecutor.runOnce();
        send(admin,HttpMethod.POST,"/anti.scam/v1/admin/community/contributions/"+second.path("contributionId").asText()+"/moderation",
                Map.of("decision","REJECT","reason","复核确认该内容不适合发布。"),200);
        JsonNode rejected = get(owner,"/anti.scam/v1/cases/"+topic+"/contributions",200).path("items").get(0);
        assertEquals("CONTENT_REJECTED",rejected.path("errorCode").asText());
        assertTrue(rejected.path("processingNote").asText().contains("不适合发布"));
    }

    // ------------------------------------------------------------------ helpers

    private long admit(Session owner, String text, String quote) throws Exception {
        JsonNode created = send(owner, HttpMethod.POST, "/anti.scam/v1/cases", submitBody(text, quote), 201);
        long topicId = Long.parseLong(created.path("topicId").asText());
        checkExecutor.runOnce();
        admissionScanner.runOnce();
        return topicId;
    }

    private void confirmInitial(long topic, Session owner, Session second, Session third) throws Exception {
        var review = get(owner,"/anti.scam/v1/cases/"+topic+"/reviews",200).path("items").get(0);
        assertEquals("INITIAL",review.path("action").asText());
        for (Session voter : List.of(owner,second,third)) cast(review,voter,"FOR");
        CLOCK.advance(Duration.ofHours(24));
        expiryScanner.runOnce();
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
        var builder = request(method, path).session(session.http);
        if (method != HttpMethod.GET) builder.with(csrf().asHeader());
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
