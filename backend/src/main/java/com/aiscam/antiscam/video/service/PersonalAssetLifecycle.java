package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.content.page.PageQuery;
import com.aiscam.antiscam.video.storage.VideoObjectStore;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PersonalAssetLifecycle {
    public enum Kind { SESSION, VIDEO }
    public record Trash(Kind kind, String targetId, Instant deletedAt, Instant purgeAt) {}
    public record Recovered(Kind kind, String targetId, Instant restoredAt) {}
    record Asset(long id, long owner, String status, LocalDateTime deletedAt, LocalDateTime purgeAt,
            String batch, String origin, String objectRef) {}
    private record Receipt(long id, LocalDateTime deletedAt, LocalDateTime restoredAt) {}

    private final JdbcTemplate jdbc;
    private final VideoObjectStore store;

    public PersonalAssetLifecycle(JdbcTemplate jdbc, VideoObjectStore store) {
        this.jdbc = jdbc;
        this.store = store;
    }

    public Trash delete(long owner, Kind kind, String rawId) {
        long id = PageQuery.id(rawId);
        Asset parent = lockParent(kind, id);
        Asset target = kind == Kind.SESSION ? parent : lockVideoRow(id);
        requireOwner(target, owner);
        requireOwner(parent, owner);
        if (target.deletedAt() != null) return trash(kind, target);
        if (parent.deletedAt() != null) throw ApiException.notFound();
        if ("RUNNING".equals(parent.status())) throw conflict("请先结束或退出进行中的演练");
        Asset child = kind == Kind.SESSION ? lockChild(id) : null;
        LocalDateTime now = now();
        if (jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM personal_restore_receipt
                  WHERE target_kind = ? AND target_id = ? AND deleted_at >= ?)
                """, Boolean.class, kind.name(), id, now)) {
            throw conflict("删除批次时间相同，请重试");
        }
        LocalDateTime purge = now.plusHours(168);
        String batch = UUID.randomUUID().toString();
        if (kind == Kind.SESSION) {
            jdbc.update("""
                    UPDATE simulation_session SET deleted_at = ?, purge_at = ?, deletion_batch = ?, delete_origin = 'SELF'
                    WHERE id = ?
                    """, now, purge, batch, id);
            jdbc.update("DELETE FROM view_footprint WHERE target_kind = 'WATCH' AND target_id = ?", id);
            if (child != null && child.deletedAt() == null) deleteVideo(child.id(), now, purge, batch, "PARENT");
        } else {
            deleteVideo(id, now, purge, batch, "SELF");
        }
        return new Trash(kind, rawId, instant(now), instant(purge));
    }

    public Recovered restore(long owner, Kind kind, String rawId, Instant deletedAt, String key) {
        long id = PageQuery.id(rawId);
        Asset parent = lockParent(kind, id);
        Asset target = kind == Kind.SESSION ? parent : lockVideoRow(id);
        requireOwner(target, owner);
        requireOwner(parent, owner);
        LocalDateTime requested = LocalDateTime.ofInstant(deletedAt, ZoneOffset.UTC);
        var receipt = jdbc.query("""
                SELECT target_id, deleted_at, restored_at FROM personal_restore_receipt
                WHERE user_id = ? AND target_kind = ? AND request_key = ?
                """, (rs, row) -> new Receipt(rs.getLong(1), rs.getObject(2, LocalDateTime.class),
                rs.getObject(3, LocalDateTime.class)), owner, kind.name(), key).stream().findFirst();
        if (receipt.isPresent()) {
            Receipt previous = receipt.get();
            if (previous.id() != id || !previous.deletedAt().equals(requested)) throw keyConflict();
            if (target.deletedAt() != null || parent.deletedAt() != null) throw conflict("记录已进入新的删除批次");
            return new Recovered(kind, rawId, instant(previous.restoredAt()));
        }
        Asset child = kind == Kind.SESSION ? lockChild(id) : null;
        LocalDateTime now = now();
        if (target.purgeAt() != null && !now.isBefore(target.purgeAt())) {
            throw new ApiException(409, "RESOURCE_EXPIRED", "记录已超过168小时的恢复期限");
        }
        if (!requested.equals(target.deletedAt()) || target.batch() == null) throw conflict("删除批次已变更");
        if (kind == Kind.VIDEO) {
            if (parent.deletedAt() != null) throw conflict("请先恢复所属会话");
            if ("SUCCEEDED".equals(target.status()) && !store.exists(target.objectRef())) {
                throw conflict("成片文件已不存在，无法恢复");
            }
            restoreVideo(id);
        } else {
            if (child != null && "PARENT".equals(child.origin()) && target.batch().equals(child.batch())) {
                restoreVideo(child.id());
            }
            jdbc.update("""
                    UPDATE simulation_session SET deleted_at = NULL, purge_at = NULL,
                      deletion_batch = NULL, delete_origin = NULL WHERE id = ?
                    """, id);
        }
        try {
            jdbc.update("""
                    INSERT INTO personal_restore_receipt
                    (user_id, target_kind, request_key, target_id, deleted_at, restored_at) VALUES (?, ?, ?, ?, ?, ?)
                    """, owner, kind.name(), key, id, requested, now);
        } catch (DuplicateKeyException race) {
            throw keyConflict();
        }
        return new Recovered(kind, rawId, instant(now));
    }

    Asset lockParent(Kind kind, long id) {
        long parentId = kind == Kind.SESSION ? id : jdbc.query("SELECT session_id FROM teaching_video WHERE id = ?",
                (rs, row) -> rs.getLong(1), id).stream().findFirst().orElseThrow(ApiException::notFound);
        return lockSession(parentId);
    }

    Asset lockSession(long id) {
        return jdbc.query("""
                SELECT id, user_id AS owner_id, status, deleted_at, purge_at, deletion_batch, delete_origin,
                  NULL AS object_ref FROM simulation_session WHERE id = ? FOR UPDATE
                """, PersonalAssetLifecycle::asset, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    Asset lockVideoRow(long id) {
        return lockVideos("id", id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    Asset lockChild(long sessionId) {
        return lockVideos("session_id", sessionId).stream().findFirst().orElse(null);
    }

    private List<Asset> lockVideos(String column, long id) {
        return jdbc.query("""
                SELECT id, owner_id, render_status AS status, deleted_at, purge_at, deletion_batch, delete_origin,
                  object_ref FROM teaching_video WHERE %s = ? FOR UPDATE
                """.formatted(column), PersonalAssetLifecycle::asset, id);
    }

    private void deleteVideo(long id, LocalDateTime now, LocalDateTime purge, String batch, String origin) {
        jdbc.update("""
                UPDATE teaching_video SET deleted_at = ?, purge_at = ?, deletion_batch = ?, delete_origin = ?,
                  render_status = IF(render_status IN ('QUEUED','RUNNING'), 'CANCELLED', render_status),
                  share_check = IF(share_check = 'REJECTED', 'REJECTED', 'PENDING'), share_checked_revision = NULL,
                  row_version = row_version + 1, updated_at = ?
                WHERE id = ?
                """, now, purge, batch, origin, now, id);
        jdbc.update("""
                UPDATE video_share SET status = 'REVOKED', revoked_at = ?
                WHERE video_id = ? AND status IN ('ACTIVE','PENDING')
                """, now, id);
        jdbc.update("DELETE FROM video_favorite WHERE target_id = ?", id);
        jdbc.update("DELETE FROM view_footprint WHERE target_kind = 'VIDEO' AND target_id = ?", id);
        jdbc.update("""
                UPDATE domain_job SET status = 'FAILED', last_error_code = 'VIDEO_DELETED',
                  lease_until = NULL, updated_at = ?
                WHERE kind IN ('VIDEO_RENDER','VIDEO_SHARE_CHECK','VIDEO_LAYOUT_V3')
                  AND (business_key = ? OR business_key LIKE CONCAT(?, ':rev%'))
                  AND (status IN ('QUEUED','RUNNING') OR (kind = 'VIDEO_SHARE_CHECK' AND status = 'SUCCEEDED'))
                """, now, "video:" + id, "video:" + id);
    }

    private void restoreVideo(long id) {
        jdbc.update("""
                UPDATE teaching_video SET deleted_at = NULL, purge_at = NULL, deletion_batch = NULL,
                  delete_origin = NULL, row_version = row_version + 1, updated_at = UTC_TIMESTAMP(3)
                WHERE id = ?
                """, id);
    }

    LocalDateTime now() { return jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)", LocalDateTime.class); }

    static Instant instant(LocalDateTime time) { return time.toInstant(ZoneOffset.UTC); }

    private static Asset asset(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Asset(rs.getLong("id"), rs.getLong("owner_id"), rs.getString("status"),
                rs.getObject("deleted_at", LocalDateTime.class), rs.getObject("purge_at", LocalDateTime.class),
                rs.getString("deletion_batch"), rs.getString("delete_origin"), rs.getString("object_ref"));
    }

    private static Trash trash(Kind kind, Asset asset) {
        return new Trash(kind, Long.toString(asset.id()), instant(asset.deletedAt()), instant(asset.purgeAt()));
    }

    private static void requireOwner(Asset asset, long owner) {
        if (asset.owner() != owner) throw ApiException.notFound();
    }

    private static ApiException conflict(String message) { return new ApiException(409, "STATE_CONFLICT", message); }

    private static ApiException keyConflict() {
        return new ApiException(409, "IDEMPOTENCY_CONFLICT", "该恢复请求编号已用于其他删除记录");
    }
}
