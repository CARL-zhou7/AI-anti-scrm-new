package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.MembershipService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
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
        "app.content.voice-store=target/test-voice", "app.v4.transcription.batch=50",
        "app.v4.transcription.retry-backoff-seconds=1"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({SubmissionService.class, SubmissionAccess.class, SubmissionRepository.class, CaseReviewService.class,
        CaseReviewRepository.class, DomainJobRepository.class, VoiceTranscriptService.class,
        VoiceTranscriptRepository.class, VoiceAudioStore.class, VoiceTranscriptExecutor.class, MembershipService.class,
        JacksonAutoConfiguration.class, VoiceTranscriptMySqlIT.FakeAsrConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class VoiceTranscriptMySqlIT {
    private static final Account OWNER = new Account("7", "sampleA", UserRole.USER);
    private static final Account OTHER = new Account("8", "sampleB", UserRole.USER);
    private static final Account GHOST = new Account("999", "ghost", UserRole.USER);
    private static final String KEY = "79a8cbb6-9a0f-4de8-8f38-a6f0ca1c7d8e";

    @TestConfiguration
    static class FakeAsrConfig {
        @Bean RecordingClient recordingClient() { return new RecordingClient(); }
    }

    static class RecordingClient implements TranscriptionClient {
        volatile String text = "合成转写文本";
        volatile RuntimeException failure;
        final List<String> calls = new CopyOnWriteArrayList<>();

        @Override public String transcribe(Path audio, String mimeType) {
            calls.add(mimeType);
            if (!Files.exists(audio)) throw new IllegalStateException("audio missing");
            if (failure != null) throw failure;
            return text;
        }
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
                    (9, 'sampleAdmin', 'fixture', 'ADMIN', UTC_TIMESTAMP(3)),
                    (10, 'sampleC', 'fixture', 'USER', UTC_TIMESTAMP(3))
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

    @Autowired VoiceTranscriptService transcripts;
    @Autowired VoiceTranscriptExecutor executor;
    @Autowired SubmissionService cases;
    @Autowired RecordingClient client;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    @org.junit.jupiter.api.BeforeEach
    void clearQueuedJobs() {
        jdbc.update("DELETE FROM domain_job WHERE kind='VOICE_TRANSCRIPT' AND status IN ('QUEUED','RUNNING')");
    }

    private static MockMultipartHttpServletRequest request(String purpose, String key, byte[] audio, String mime) {
        var request = new MockMultipartHttpServletRequest();
        request.addFile(new MockMultipartFile("audio", "sample.wav", mime, audio));
        request.addParameter("purpose", purpose);
        request.addParameter("requestKey", key);
        return request;
    }

    private static MockMultipartHttpServletRequest request(String purpose, String key, byte[] audio) {
        return request(purpose, key, audio, "audio/wav");
    }

    private static void assertError(int status, String code, Executable executable) {
        var error = assertThrows(ApiException.class, executable);
        assertEquals(status, error.status);
        assertEquals(code, error.code);
    }

    private static byte[] wav(int millis) {
        int rate = 8000;
        int channels = 1;
        int bits = 16;
        int data = (int) ((long) rate * channels * bits / 8 * millis / 1000);
        return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + data)
                .put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) channels).putInt(rate)
                .putInt(rate * channels * bits / 8).putShort((short) (channels * bits / 8)).putShort((short) bits)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(data).put(new byte[data]).array();
    }

    private long id(VoiceTranscriptService.TranscriptView view) {
        return Long.parseLong(view.transcriptId());
    }

    private ObjectNode caseBody(long transcriptId) {
        var body = mapper.createObjectNode().put("category", "TASK_REBATE").put("text", "合成文字稿")
                .put("requestKey", UUID.randomUUID().toString()).put("transcriptId", transcriptId);
        body.putArray("sources").addObject().put("type", "TESTIMONY").put("quote", "合成摘录").put("locator", "甲");
        return body;
    }

    @Test
    void uploadStoresAPrivateDraftAndEnforcesTheRequestContract() {
        byte[] audio = wav(1000);
        var first = transcripts.upload(OWNER, request("SUBMISSION", KEY, audio));
        assertEquals("PENDING", first.status());
        assertNull(first.text());
        assertTrue(first.expiresAt().isAfter(Instant.now()));
        var id = id(first);
        assertEquals(7L, jdbc.queryForObject("SELECT owner_id FROM voice_transcript WHERE id=?", Long.class, id));
        assertEquals("SUBMISSION", jdbc.queryForObject("SELECT purpose FROM voice_transcript WHERE id=?",
                String.class, id));

        assertEquals(id, id(transcripts.upload(OWNER, request("SUBMISSION", KEY, audio))), "同键同内容回放");
        assertError(409, "IDEMPOTENCY_CONFLICT",
                () -> transcripts.upload(OWNER, request("SUBMISSION", KEY, wav(2000))));
        assertError(422, "VALIDATION_FAILED",
                () -> transcripts.upload(OWNER, request("OTHER", UUID.randomUUID().toString(), audio)));
        assertError(422, "VALIDATION_FAILED", () -> transcripts.upload(OWNER, request("SUBMISSION", "bad", audio)));
        assertError(415, "UNSUPPORTED_MEDIA_TYPE", () -> transcripts.upload(OWNER,
                request("SUBMISSION", UUID.randomUUID().toString(), audio, "text/plain")));
        assertError(422, "VALIDATION_FAILED", () -> transcripts.upload(OWNER,
                request("SUBMISSION", UUID.randomUUID().toString(), new byte[0])));
        assertError(422, "VALIDATION_FAILED", () -> transcripts.upload(OWNER,
                request("SUBMISSION", UUID.randomUUID().toString(), wav(301_000))));
        assertError(401, "UNAUTHENTICATED",
                () -> transcripts.upload(GHOST, request("SUBMISSION", UUID.randomUUID().toString(), audio)));
    }

    @Test
    void discussionDictationProducesAnOwnerOnlyDraft() {
        byte[] audio = wav(1000);
        var outsider = new Account("10", "sampleC", UserRole.USER);
        assertError(403, "FORBIDDEN",
                () -> transcripts.upload(outsider, request("DISCUSSION", UUID.randomUUID().toString(), audio)));

        var draft = transcripts.upload(OWNER, request("DISCUSSION", UUID.randomUUID().toString(), audio));
        assertEquals("PENDING", draft.status());
        assertEquals("DISCUSSION", jdbc.queryForObject("SELECT purpose FROM voice_transcript WHERE id=?",
                String.class, id(draft)));
        executor.runOnce();
        var ready = transcripts.get(OWNER, draft.transcriptId());
        assertEquals("READY", ready.status());
        assertEquals(client.text, ready.text());
        assertError(404, "NOT_FOUND", () -> transcripts.get(OTHER, draft.transcriptId()));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM community_comment WHERE author_id=7", Long.class));
    }

    @Test
    void chatDictationIsAvailableWithoutVolunteerMembershipAndStaysPrivate() {
        var user = new Account("10", "sampleC", UserRole.USER);
        var draft = transcripts.upload(user, request("CHAT", UUID.randomUUID().toString(), wav(1000)));
        assertEquals("CHAT", jdbc.queryForObject("SELECT purpose FROM voice_transcript WHERE id=?",
                String.class, id(draft)));
        executor.runOnce();
        assertEquals(client.text, transcripts.get(user, draft.transcriptId()).text());
        assertError(404, "NOT_FOUND", () -> transcripts.get(OTHER, draft.transcriptId()));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM im_message WHERE author_id=10", Long.class));
    }

    @Test
    void onlyTheOwnerCanReadAndExpiryIsTerminal() {
        var draft = transcripts.upload(OWNER, request("SUBMISSION", UUID.randomUUID().toString(), wav(1000)));
        var id = id(draft);
        assertEquals("PENDING", transcripts.get(OWNER, draft.transcriptId()).status());
        assertError(404, "NOT_FOUND", () -> transcripts.get(OTHER, draft.transcriptId()));
        assertError(404, "NOT_FOUND", () -> transcripts.get(OWNER, "not-a-number"));

        jdbc.update("UPDATE voice_transcript SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id=?", id);
        assertError(409, "RESOURCE_EXPIRED", () -> transcripts.get(OWNER, draft.transcriptId()));
        assertEquals("EXPIRED", jdbc.queryForObject("SELECT status FROM voice_transcript WHERE id=?", String.class,
                id));
        assertError(409, "RESOURCE_EXPIRED", () -> transcripts.get(OWNER, draft.transcriptId()));
    }

    @Test
    void successfulTranscriptionBecomesReadyAndIsLinkedToTheVersion() {
        var draft = transcripts.upload(OWNER, request("SUBMISSION", UUID.randomUUID().toString(), wav(1000)));
        var id = id(draft);
        executor.runOnce();
        var ready = transcripts.get(OWNER, draft.transcriptId());
        assertEquals("READY", ready.status());
        assertEquals("合成转写文本", ready.text());
        assertEquals("audio/wav", client.calls.getLast());

        var write = cases.submit(OWNER, null, caseBody(id));
        var detail = cases.detail(OWNER, write.topicId(), null);
        assertEquals("合成文字稿", detail.text());
        assertEquals(id, jdbc.queryForObject("SELECT transcript_id FROM case_version WHERE id=?", Long.class,
                Long.parseLong(write.versionId())));
        assertEquals("[]", jdbc.queryForObject("SELECT answers_json FROM case_version WHERE id=?", String.class,
                Long.parseLong(write.versionId())));
    }

    @Test
    void anUnavailableAdapterFailsLoudlyAndTheDraftCannotBeSubmitted() {
        client.failure = new TranscriptionUnavailableException("ASR_NOT_CONFIGURED", "ASR adapter is not configured");
        try {
            var draft = transcripts.upload(OWNER, request("SUBMISSION", UUID.randomUUID().toString(), wav(1000)));
            var id = id(draft);
            executor.runOnce();
            var failed = transcripts.get(OWNER, draft.transcriptId());
            assertEquals("FAILED", failed.status());
            assertEquals("ASR_NOT_CONFIGURED", failed.errorCode());
            assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM domain_job WHERE business_key=?",
                    String.class, "voice_transcript:" + id));
            assertError(422, "VALIDATION_FAILED", () -> cases.submit(OWNER, null, caseBody(id)));
        } finally {
            client.failure = null;
        }
    }

    @Test
    void reversePurposeCannotBackASubmission() {
        var draft = transcripts.upload(OWNER, request("REVERSE", UUID.randomUUID().toString(), wav(1000)));
        var id = id(draft);
        executor.runOnce();
        assertEquals("READY", transcripts.get(OWNER, draft.transcriptId()).status());
        assertError(422, "VALIDATION_FAILED", () -> cases.submit(OWNER, null, caseBody(id)));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM case_version WHERE transcript_id=?", Integer.class,
                id));
    }

    @Test
    void pendingAndExpiredDraftsCannotBeSubmitted() {
        var draft = transcripts.upload(OWNER, request("SUBMISSION", UUID.randomUUID().toString(), wav(1000)));
        var id = id(draft);
        assertError(422, "VALIDATION_FAILED", () -> cases.submit(OWNER, null, caseBody(id)));

        executor.runOnce();
        assertEquals("READY", transcripts.get(OWNER, draft.transcriptId()).status());
        jdbc.update("UPDATE voice_transcript SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id=?", id);
        assertError(409, "RESOURCE_EXPIRED", () -> cases.submit(OWNER, null, caseBody(id)));
        assertEquals("EXPIRED", jdbc.queryForObject("SELECT status FROM voice_transcript WHERE id=?", String.class,
                id));
    }
}
