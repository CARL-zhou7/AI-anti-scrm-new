package com.aiscam.antiscam.history;

import static com.aiscam.antiscam.history.service.PersonalActivityService.Kind.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.history.service.HistoryService;
import com.aiscam.antiscam.history.service.PersonalActivityService;
import com.aiscam.antiscam.history.web.dto.HistoryViews.HistoryDetail;
import com.aiscam.antiscam.config.SimulationProperties;
import com.aiscam.antiscam.media.TempAudioStore;
import com.aiscam.antiscam.video.service.PersonalAssetLifecycle;
import com.aiscam.antiscam.video.service.PersonalAssetPurge;
import com.aiscam.antiscam.video.storage.VideoObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "PERSONAL_HOME_TEST_MYSQL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/personal_home_it")
class PersonalActivityMySqlIT {
    @TempDir Path temp;

    @Test
    void migratesLegacyDataAndIsolatesListsVisitsAndCursors() {
        var source = newDatabase();
        var jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).target("64").load().migrate();
        jdbc.update("""
                INSERT INTO sys_user(id,username,password_hash,role) VALUES
                (701,'fixtureA','fixture','USER'), (702,'fixtureB','fixture','USER')
                """);
        insertSession(jdbc, 11, 701, "甲的旧记录");
        insertSession(jdbc, 12, 701, "甲的另一条");
        insertSession(jdbc, 13, 702, "乙的旧记录");
        jdbc.update("""
                INSERT INTO simulation_report(session_id,status,content_schema_version,queued_at,
                  started_at,finished_at,attempt_no,task_token,content_json)
                VALUES (11,'SUCCEEDED',3,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),1,UUID(),
                    JSON_OBJECT('summary','旧结构原文'))
                """);
        jdbc.update("INSERT INTO simulation_round(id,session_id,round_no) VALUES (111,11,1)");
        jdbc.update("""
                INSERT INTO simulation_fund_flow
                  (session_id,round_id,sequence_no,flow_type,purpose,amount_yuan,balance_after_yuan,occurred_at)
                VALUES (11,111,1,'PAYMENT','INITIAL_PAYMENT',100,900,UTC_TIMESTAMP(3))
                """);

        var flyway = Flyway.configure().dataSource(source).load();
        flyway.migrate();
        flyway.validate();
        assertEquals("72", flyway.info().current().getVersion().getVersion());
        assertEquals("旧结构原文", jdbc.queryForObject("""
                SELECT content_json->>'$.summary' FROM simulation_report WHERE session_id=11
                """, String.class));
        assertEquals(100, jdbc.queryForObject("SELECT amount_yuan FROM simulation_fund_flow WHERE session_id=11", Integer.class));
        var history = mock(HistoryService.class);
        var detail = mock(HistoryDetail.class);
        when(history.detail(701, "11", false)).thenReturn(detail);
        when(history.detail(702, "11", false)).thenThrow(ApiException.notFound());
        var service = new PersonalActivityService(new NamedParameterJdbcTemplate(source), history);
        insertSession(jdbc, 14, 701, "甲的反向记录");
        jdbc.update("UPDATE simulation_session SET mode='REVERSE' WHERE id=14");
        var reverse = service.list(701, REVERSE, null, 20).items().getFirst();
        assertEquals("14", reverse.targetId());
        assertEquals("REVERSE", reverse.mode());
        assertEquals("INTERRUPTED", reverse.status());
        assertTrue(service.list(702, REVERSE, null, 20).items().isEmpty());
        assertThrows(ApiException.class, () -> service.openWatch(701, "14"));
        var lifecycle = new PersonalAssetLifecycle(jdbc, new VideoObjectStore(temp.resolve("reverse")));
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var trash = tx.execute(t -> lifecycle.delete(701, PersonalAssetLifecycle.Kind.SESSION, "14"));
        assertTrue(service.list(701, REVERSE, null, 20).items().isEmpty());
        tx.execute(t -> lifecycle.restore(701, PersonalAssetLifecycle.Kind.SESSION, "14", trash.deletedAt(),
                UUID.randomUUID().toString()));
        assertEquals("14", service.list(701, REVERSE, null, 20).items().getFirst().targetId());

        var first = service.list(701, WATCH, null, 1);
        assertEquals("12", first.items().getFirst().targetId());
        assertEquals("11", service.list(701, WATCH, first.nextCursor(), 1).items().getFirst().targetId());
        assertThrows(ApiException.class, () -> service.list(702, WATCH, first.nextCursor(), 1));
        assertThrows(ApiException.class, () -> service.list(701, REPORT, first.nextCursor(), 1));
        var reports = service.list(701, REPORT, null, 20);
        assertEquals(1, reports.items().size());
        assertEquals("甲的旧记录", reports.items().getFirst().title());
        assertEquals(3, reports.items().getFirst().contractVersion());
        assertTrue(service.list(702, REPORT, null, 20).items().isEmpty());
        assertTrue(service.list(701, FOOTPRINT, null, 20).items().isEmpty());
        assertThrows(ApiException.class, () -> service.openWatch(702, "11"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM view_footprint", Integer.class));
        assertSame(detail, service.openWatch(701, "11"));
        jdbc.update("UPDATE view_footprint SET last_viewed_at = '2026-01-01 00:00:00' WHERE user_id = 701");
        assertSame(detail, service.openWatch(701, "11"));
        var visits = service.list(701, FOOTPRINT, null, 20).items();
        assertEquals(1, visits.size());
        assertEquals("11", visits.getFirst().targetId());
        assertTrue(visits.getFirst().at().isAfter(java.time.Instant.parse("2026-01-01T00:00:00Z")));
        assertTrue(service.list(702, FOOTPRINT, null, 20).items().isEmpty());
    }

    @Test
    void footprintsUseLastOpeningWithin72HoursAndRequireCurrentAccess() {
        var source = newDatabase();
        Flyway.configure().dataSource(source).load().migrate();
        var jdbc = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var history = mock(HistoryService.class);
        var detail = mock(HistoryDetail.class);
        when(history.detail(701, "31", false)).thenReturn(detail);
        var activity = new PersonalActivityService(new NamedParameterJdbcTemplate(source), history);
        jdbc.update("""
                INSERT INTO sys_user(id,username,password_hash,role) VALUES (701,'testA','fixture','USER'), (702,'testB','fixture','USER')
                """);
        insertSession(jdbc, 31, 701, "到期的观看");
        insertSession(jdbc, 32, 701, "仍可访问的观看");
        insertVideo(jdbc, 131, 31, "videos/31/r1/final.mp4");
        jdbc.update("""
                INSERT INTO video_share(id,video_id,token_hash,token_nonce,video_revision,status,share_check,created_at)
                VALUES (201,131,UNHEX(SHA2('fixture-share',256)),UNHEX(MD5('fixture-share')),1,'ACTIVE','PASSED',UTC_TIMESTAMP(3))
                """);
        jdbc.update("""
                INSERT INTO view_footprint(user_id,target_kind,target_id,last_viewed_at,share_id) VALUES
                (701,'WATCH',31,'2026-12-10 12:00:00.000',NULL),
                (701,'WATCH',32,'2026-12-10 12:00:00.001',NULL),
                (702,'VIDEO',131,'2026-12-10 11:59:59.999',201)
                """);

        var now = Instant.parse("2026-12-13T12:00:00Z");
        tx.executeWithoutResult(status -> {
            jdbc.execute("SET timestamp = " + now.getEpochSecond());
            assertEquals("32", activity.list(701, FOOTPRINT, null, 10).items().getFirst().targetId());
            assertEquals(1, activity.list(701, FOOTPRINT, null, 10).items().size());
            assertTrue(activity.list(702, FOOTPRINT, null, 10).items().isEmpty());
            assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM view_footprint", Integer.class));
            assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM simulation_session WHERE id IN (31,32)", Integer.class));
            assertThrows(ApiException.class, () -> activity.openWatch(702, "31"));
            activity.openWatch(701, "31");
            var first = activity.list(701, FOOTPRINT, null, 1);
            assertEquals("31", first.items().getFirst().targetId());
            assertNotNull(first.nextCursor());
            assertEquals("32", activity.list(701, FOOTPRINT, first.nextCursor(), 1).items().getFirst().targetId());
            jdbc.execute("SET timestamp = " + now.plusSeconds(1).getEpochSecond());
            activity.openWatch(701, "31");
            var renewed = activity.list(701, FOOTPRINT, null, 1);
            assertEquals("31", renewed.items().getFirst().targetId());
            assertEquals(now.plusSeconds(1), renewed.items().getFirst().at());
            var second = activity.list(701, FOOTPRINT, first.nextCursor(), 1);
            assertNull(second.nextCursor());
            assertTrue(second.items().isEmpty());
        });

        tx.executeWithoutResult(status -> {
            jdbc.execute("SET timestamp = " + now.getEpochSecond());
            jdbc.update("UPDATE view_footprint SET last_viewed_at=UTC_TIMESTAMP(3) WHERE user_id=702");
            assertEquals("131", activity.list(702, FOOTPRINT, null, 10).items().getFirst().targetId());
            jdbc.update("UPDATE video_share SET status='REVOKED', revoked_at=UTC_TIMESTAMP(3) WHERE id=201");
            assertTrue(activity.list(702, FOOTPRINT, null, 10).items().isEmpty());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM teaching_video WHERE id=131", Integer.class));
        });
    }

    @Test
    void restoresOnlyTheMatchingBatchAndPurgesAtTheDeadline() {
        var source = newDatabase();
        var flyway = Flyway.configure().dataSource(source).load();
        flyway.migrate();
        flyway.validate();
        assertEquals("72", flyway.info().current().getVersion().getVersion());
        var jdbc = new JdbcTemplate(source);
        jdbc.update("""
                INSERT INTO sys_user(id,username,password_hash,role) VALUES (701,'testA','fixture','USER'), (702,'testB','fixture','USER')
                """);
        insertSession(jdbc, 21, 701, "单删测试会话");
        insertSession(jdbc, 22, 701, "级联测试会话");
        var store = new VideoObjectStore(temp.resolve("video"));
        String file21 = store.write("videos/21/r1/final.mp4", new byte[]{1, 2});
        String file22 = store.write("videos/22/r1/final.mp4", new byte[]{3, 4});
        insertVideo(jdbc, 121, 21, file21);
        insertVideo(jdbc, 122, 22, file22);
        jdbc.update("""
                INSERT INTO simulation_report(session_id,status,content_schema_version,queued_at)
                VALUES (22,'PENDING',3,UTC_TIMESTAMP(3))
                """);
        jdbc.update("INSERT INTO simulation_round(id,session_id,round_no) VALUES (221,22,1)");
        jdbc.update("""
                INSERT INTO simulation_fund_flow
                  (session_id,round_id,sequence_no,flow_type,purpose,amount_yuan,balance_after_yuan,occurred_at)
                VALUES (22,221,1,'PAYMENT','INITIAL_PAYMENT',100,900,UTC_TIMESTAMP(3))
                """);
        jdbc.update("INSERT INTO video_favorite VALUES (701,122,NULL,UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO view_footprint VALUES (701,'WATCH',22,UTC_TIMESTAMP(3),NULL)");
        var manager = new DataSourceTransactionManager(source);
        var tx = new TransactionTemplate(manager);
        var lifecycle = new PersonalAssetLifecycle(jdbc, store);
        var activities = new PersonalActivityService(new NamedParameterJdbcTemplate(source), mock(HistoryService.class));
        var session = PersonalAssetLifecycle.Kind.SESSION;
        var video = PersonalAssetLifecycle.Kind.VIDEO;

        var first = tx.execute(t -> lifecycle.delete(701, video, "121"));
        var parent = tx.execute(t -> lifecycle.delete(701, session, "21"));
        assertEquals(Duration.ofHours(168), Duration.between(first.deletedAt(), first.purgeAt()));
        assertEquals(first, tx.execute(t -> lifecycle.delete(701, video, "121")));
        assertEquals(404, assertThrows(ApiException.class, () -> tx.execute(t -> lifecycle.delete(702, session, "21"))).status);
        assertEquals(409, assertThrows(ApiException.class, () -> tx.execute(t ->
                lifecycle.restore(701, video, "121", first.deletedAt(), UUID.randomUUID().toString()))).status);
        assertEquals(1, activities.trash(701, null, null, 10).items().size());
        assertTrue(activities.trash(702, null, null, 10).items().isEmpty());
        tx.execute(t -> lifecycle.restore(701, session, "21", parent.deletedAt(), UUID.randomUUID().toString()));
        assertEquals(first, activities.trash(701, video, null, 10).items().getFirst());
        var videoKey = UUID.randomUUID().toString();
        var recovered = tx.execute(t -> lifecycle.restore(701, video, "121", first.deletedAt(), videoKey));
        assertEquals(recovered, tx.execute(t -> lifecycle.restore(701, video, "121", first.deletedAt(), videoKey)));
        assertTrue(store.exists(file21));

        var deleted = tx.execute(t -> lifecycle.delete(701, session, "22"));
        assertTrue(activities.list(701, REPORT, null, 10).items().isEmpty());
        assertTrue(activities.list(701, FAVORITE, null, 10).items().isEmpty());
        assertTrue(activities.list(701, FOOTPRINT, null, 10).items().isEmpty());
        assertTrue(store.exists(file22));
        tx.execute(t -> {
            jdbc.execute("SET timestamp = " + deleted.deletedAt().plus(Duration.ofHours(167)).getEpochSecond());
            return lifecycle.restore(701, session, "22", deleted.deletedAt(), UUID.randomUUID().toString());
        });
        assertEquals("22", activities.list(701, REPORT, null, 10).items().getFirst().targetId());
        assertEquals(2, activities.list(701, VIDEO, null, 10).items().size());
        assertTrue(activities.list(701, FAVORITE, null, 10).items().isEmpty());
        assertTrue(activities.list(701, FOOTPRINT, null, 10).items().isEmpty());

        Instant expiry = Instant.parse("2030-01-08T00:00:00Z");
        var expired = tx.execute(t -> {
            jdbc.execute("SET timestamp = " + expiry.minus(Duration.ofHours(168)).getEpochSecond());
            return lifecycle.delete(701, session, "22");
        });
        assertEquals(expiry, expired.purgeAt());
        var rejected = assertThrows(ApiException.class, () -> tx.execute(t -> {
            jdbc.execute("SET timestamp = " + expiry.getEpochSecond());
            return lifecycle.restore(701, session, "22", expired.deletedAt(), UUID.randomUUID().toString());
        }));
        assertEquals("RESOURCE_EXPIRED", rejected.code);
        var properties = new SimulationProperties();
        properties.setAudioTempDir(temp.resolve("audio").toString());
        var purge = new PersonalAssetPurge(jdbc, lifecycle, store, new TempAudioStore(properties, new ObjectMapper()), manager);
        tx.executeWithoutResult(t -> {
            jdbc.execute("SET timestamp = " + expiry.getEpochSecond());
            purge.purgeDue();
        });
        assertFalse(store.exists(file22));
        assertTrue(store.exists(file21));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM simulation_session WHERE id=22", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM simulation_fund_flow WHERE session_id=22", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM simulation_report WHERE session_id=22", Integer.class));
        assertEquals(404, assertThrows(ApiException.class, () -> tx.execute(t ->
                lifecycle.restore(701, session, "22", expired.deletedAt(), UUID.randomUUID().toString()))).status);

        insertSession(jdbc, 23, 701, "渲染取消测试会话");
        insertVideo(jdbc, 123, 23, "videos/23/r1/snapshot.json");
        jdbc.update("UPDATE teaching_video SET render_status='RUNNING', object_ref=NULL WHERE id=123");
        jdbc.update("""
                INSERT INTO domain_job(kind,business_key,payload_ref,status,attempts,lease_generation,run_after,
                  lease_until,created_at,updated_at)
                VALUES ('VIDEO_RENDER','video:123','videos/23/r1/snapshot.json','RUNNING',1,1,UTC_TIMESTAMP(3),
                  TIMESTAMPADD(MINUTE,1,UTC_TIMESTAMP(3)),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """);
        var rendering = tx.execute(t -> lifecycle.delete(701, session, "23"));
        tx.execute(t -> lifecycle.restore(701, session, "23", rendering.deletedAt(), UUID.randomUUID().toString()));
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT render_status FROM teaching_video WHERE id=123", String.class));
        assertEquals("VIDEO_DELETED", jdbc.queryForObject("""
                SELECT last_error_code FROM domain_job WHERE business_key='video:123' AND lease_until IS NULL
                """, String.class));
    }

    private DriverManagerDataSource newDatabase() {
        String server = System.getenv("PERSONAL_HOME_TEST_MYSQL");
        String url = server + "_" + UUID.randomUUID().toString().replace("-", "")
                + "?createDatabaseIfNotExist=true&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";
        return new DriverManagerDataSource(url, "root", "");
    }

    private void insertVideo(JdbcTemplate jdbc, long id, long sessionId, String objectRef) {
        jdbc.update("""
                INSERT INTO teaching_video(id,session_id,owner_id,kind,rendered_revision,render_status,snapshot_ref,
                  snapshot_hash,object_ref,share_check,share_checked_revision,label,created_at,updated_at)
                VALUES (?, ?,701,'FULL',1,'SUCCEEDED',?,UNHEX(SHA2('fixture',256)),?,'PASSED',1,'AI 模拟',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, id, sessionId, objectRef, objectRef);
    }

    private void insertSession(JdbcTemplate jdbc, int id, int owner, String title) {
        jdbc.update("""
                INSERT INTO simulation_session(id,user_id,start_request_id,scenario_id,scammer_profile_id,victim_profile_id,
                  scenario_snapshot,scammer_snapshot,victim_snapshot,scammer_prompt_id,victim_prompt_id,narrator_prompt_id,
                  report_prompt_id,runtime_snapshot,status,current_round_no,started_at,received_at,timing_evidence,deadline_at,ended_at,
                  interruption_code)
                SELECT ?,?,UUID(),(SELECT MIN(id) FROM fraud_scenario),(SELECT MIN(id) FROM scammer_profile),
                  (SELECT MIN(id) FROM victim_profile),JSON_OBJECT('name',?), '{}','{}',
                  (SELECT id FROM agent_prompt WHERE prompt_type='SCAMMER' AND is_active=1),
                  (SELECT id FROM agent_prompt WHERE prompt_type='VICTIM' AND is_active=1),
                  (SELECT id FROM agent_prompt WHERE prompt_type='NARRATOR' AND is_active=1),
                  (SELECT id FROM agent_prompt WHERE prompt_type='REPORT' AND is_active=1),
                  '{}','INTERRUPTED',0,'2026-10-19 08:00:00','2026-10-19 08:00:00','{}',
                  '2026-10-19 08:10:00','2026-10-19 08:01:00','USER_EXIT'
                """, id, owner, title);
    }
}
