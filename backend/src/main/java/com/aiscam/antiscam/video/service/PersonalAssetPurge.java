package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.media.TempAudioStore;
import com.aiscam.antiscam.video.storage.VideoObjectStore;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "app.personal-home.purge-enabled", havingValue = "true")
public class PersonalAssetPurge {
    private static final Logger log = LoggerFactory.getLogger(PersonalAssetPurge.class);

    private final JdbcTemplate jdbc;
    private final PersonalAssetLifecycle lifecycle;
    private final VideoObjectStore store;
    private final TempAudioStore audio;
    private final TransactionTemplate transactions;

    public PersonalAssetPurge(JdbcTemplate jdbc, PersonalAssetLifecycle lifecycle, VideoObjectStore store,
            TempAudioStore audio, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.lifecycle = lifecycle;
        this.store = store;
        this.audio = audio;
        this.transactions = new TransactionTemplate(manager);
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void purgeDue() {
        for (long id : due("simulation_session")) purge(PersonalAssetLifecycle.Kind.SESSION, id);
        for (long id : due("teaching_video")) purge(PersonalAssetLifecycle.Kind.VIDEO, id);
    }

    private List<Long> due(String table) {
        return jdbc.queryForList("SELECT id FROM " + table
                + " WHERE purge_at <= UTC_TIMESTAMP(3) ORDER BY purge_at, id LIMIT 100", Long.class);
    }

    private void purge(PersonalAssetLifecycle.Kind kind, long id) {
        try {
            transactions.executeWithoutResult(tx -> {
                var parent = lifecycle.lockParent(kind, id);
                var target = kind == PersonalAssetLifecycle.Kind.SESSION ? parent : lifecycle.lockVideoRow(id);
                var child = kind == PersonalAssetLifecycle.Kind.SESSION ? lifecycle.lockChild(id) : null;
                if (target.purgeAt() == null || lifecycle.now().isBefore(target.purgeAt())) return;
                if (kind == PersonalAssetLifecycle.Kind.VIDEO) {
                    purgeVideo(parent.id(), id);
                } else {
                    if (child != null) purgeVideo(id, child.id());
                    purgeSession(id);
                }
            });
        } catch (ApiException missing) {
            if (missing.status != 404) throw missing;
        } catch (RuntimeException failure) {
            log.warn("personal asset purge failed kind={} id={} error={}", kind, id, failure.getClass().getSimpleName());
        }
    }

    private void purgeVideo(long session, long video) {
        store.purgeSession(session);
        String ref = "video:" + video;
        jdbc.update("""
                DELETE FROM command_receipt WHERE result_ref = ? OR result_ref IN (
                  SELECT CONCAT('share:', id) FROM video_share WHERE video_id = ?)
                """, ref, video);
        jdbc.update("DELETE FROM personal_restore_receipt WHERE target_kind = 'VIDEO' AND target_id = ?", video);
        jdbc.update("DELETE FROM view_footprint WHERE target_kind = 'VIDEO' AND target_id = ?", video);
        jdbc.update("DELETE FROM video_share WHERE video_id = ?", video);
        jdbc.update("""
                DELETE FROM domain_job WHERE kind IN ('VIDEO_RENDER','VIDEO_SHARE_CHECK','VIDEO_LAYOUT_V3')
                  AND (business_key = ? OR business_key LIKE CONCAT(?, ':rev%'))
                """, ref, ref);
        jdbc.update("DELETE FROM teaching_video WHERE id = ?", video);
    }

    private void purgeSession(long id) {
        audio.release(id);
        jdbc.update("""
                DELETE src FROM scene_rule_source src JOIN simulation_intervention i ON i.id = src.intervention_id
                WHERE i.session_id = ?
                """, id);
        for (String table : List.of("simulation_intervention", "simulation_scammer_draft", "simulation_waiting_item",
                "simulation_trust_event", "simulation_fund_flow", "simulation_report")) {
            jdbc.update("DELETE FROM " + table + " WHERE session_id = ?", id);
        }
        jdbc.update("""
                DELETE m FROM simulation_message m JOIN simulation_round r ON r.id = m.round_id
                WHERE r.session_id = ?
                """, id);
        jdbc.update("DELETE FROM simulation_round WHERE session_id = ?", id);
        jdbc.update("DELETE FROM view_footprint WHERE target_kind = 'WATCH' AND target_id = ?", id);
        jdbc.update("DELETE FROM personal_restore_receipt WHERE target_kind = 'SESSION' AND target_id = ?", id);
        jdbc.update("DELETE FROM simulation_session WHERE id = ?", id);
    }
}
