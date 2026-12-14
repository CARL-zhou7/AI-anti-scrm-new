package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.content.page.PageQuery;
import com.aiscam.antiscam.video.domain.VideoShareRepository;
import com.aiscam.antiscam.video.storage.VideoObjectStore;
import com.aiscam.antiscam.video.web.VideoViews;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PersonalVideoAccess {
    // This predicate also gates the activity index. The media service rechecks the live share and file on every read.
    public static final String LIVE_SHARE = """
            (sh.video_id = v.id AND sh.status = 'ACTIVE' AND sh.share_check = 'PASSED'
              AND (sh.expires_at IS NULL OR sh.expires_at > UTC_TIMESTAMP(3))
              AND v.kind = 'FULL' AND v.render_status = 'SUCCEEDED' AND v.object_ref IS NOT NULL
              AND v.share_check = 'PASSED' AND sh.video_revision = v.rendered_revision
              AND sh.video_revision = v.share_checked_revision)
            """;
    public record Visit(VideoViews.Video video, VideoViews.PublicVideo shared, boolean favorite) {}

    private final JdbcTemplate jdbc;
    private final PersonalAssetLifecycle lifecycle;
    private final VideoService videos;
    private final VideoShareRepository shares;
    private final ShareTokens tokens;
    private final VideoObjectStore store;

    public PersonalVideoAccess(JdbcTemplate jdbc, PersonalAssetLifecycle lifecycle, VideoService videos,
            VideoShareRepository shares, ShareTokens tokens, VideoObjectStore store) {
        this.jdbc = jdbc;
        this.lifecycle = lifecycle;
        this.videos = videos;
        this.shares = shares;
        this.tokens = tokens;
        this.store = store;
    }

    public boolean favorite(long user, String rawId, String token) {
        long id = PageQuery.id(rawId);
        var video = lockVisible(id);
        Long shareId = null;
        if (video.owner() != user) {
            var published = videos.published(token);
            if (published.video().getId() != id) throw ApiException.notFound();
            shareId = published.share().getId();
        }
        jdbc.update("""
                INSERT INTO video_favorite(user_id, target_id, share_id, created_at)
                VALUES (?, ?, ?, UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE share_id = ?
                """, user, id, shareId, shareId);
        return true;
    }

    public boolean unfavorite(long user, String rawId) {
        jdbc.update("DELETE FROM video_favorite WHERE user_id = ? AND target_id = ?", user, PageQuery.id(rawId));
        return false;
    }

    public Visit open(long user, String rawId) {
        return videoDetail(user, rawId, true);
    }

    public Visit view(long user, String rawId) {
        return videoDetail(user, rawId, false);
    }

    private Visit videoDetail(long user, String rawId, boolean recordOpening) {
        long id = PageQuery.id(rawId);
        var video = lockVisible(id);
        if (video.owner() == user) {
            var detail = videos.view(user, rawId);
            if ("SUCCEEDED".equals(video.status()) && !store.exists(video.objectRef())) throw ApiException.notFound();
            if (recordOpening) recordVisit(user, id, null);
            return new Visit(detail, null, isFavorite(user, id, false));
        }
        var published = savedShare(user, id);
        if (recordOpening) recordVisit(user, id, published.share().getId());
        return new Visit(null, publicDetail(published), isFavorite(user, id, true));
    }

    public Visit openShared(long user, String token) {
        return sharedDetail(user, token, true);
    }

    public Visit viewShared(long user, String token) {
        return sharedDetail(user, token, false);
    }

    private Visit sharedDetail(long user, String token, boolean recordOpening) {
        if (!tokens.isWellFormed(token)) throw ApiException.notFound();
        long id = jdbc.query("SELECT video_id FROM video_share WHERE token_hash = ?",
                (rs, index) -> rs.getLong(1), tokens.hash(token)).stream().findFirst().orElseThrow(ApiException::notFound);
        var video = lockVisible(id);
        var view = videos.publicView(token);
        if (recordOpening) recordVisit(user, id, video.owner() == user ? null : Long.parseLong(view.shareId()));
        return new Visit(null, view, isFavorite(user, id, video.owner() != user));
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public VideoService.MediaFile savedMedia(long user, String rawId) {
        var published = savedShare(user, PageQuery.id(rawId));
        var path = store.requireFile(published.video().getObjectRef());
        return new VideoService.MediaFile(path, VideoService.VideoMediaSize.size(path));
    }

    private VideoService.Published savedShare(long user, long id) {
        long share = jdbc.query("""
                SELECT sh.id FROM teaching_video v
                JOIN simulation_session s ON s.id = v.session_id AND s.user_id = v.owner_id
                  AND s.deleted_at IS NULL AND s.mode = 'WATCH'
                JOIN video_share sh ON sh.video_id = v.id
                WHERE v.id = ? AND v.deleted_at IS NULL AND %s AND (
                  EXISTS(SELECT 1 FROM video_favorite f WHERE f.user_id = ? AND f.target_id = v.id AND f.share_id = sh.id)
                  OR EXISTS(SELECT 1 FROM view_footprint f WHERE f.user_id = ? AND f.target_kind = 'VIDEO'
                      AND f.target_id = v.id AND f.share_id = sh.id))
                ORDER BY sh.id DESC LIMIT 1
                """.formatted(LIVE_SHARE), (rs, index) -> rs.getLong(1), id, user, user)
                .stream().findFirst().orElseThrow(ApiException::notFound);
        return videos.published(shares.findById(share).orElseThrow(ApiException::notFound));
    }

    private VideoViews.PublicVideo publicDetail(VideoService.Published published) {
        var video = published.video();
        return new VideoViews.PublicVideo(video.getLabel(), true,
                "/anti.scam/v1/videos/" + video.getId() + "/saved-media",
                Long.toString(published.share().getId()), Long.toString(video.getId()));
    }

    private PersonalAssetLifecycle.Asset lockVisible(long id) {
        var parent = lifecycle.lockParent(PersonalAssetLifecycle.Kind.VIDEO, id);
        var video = lifecycle.lockVideoRow(id);
        if (parent.deletedAt() != null || video.deletedAt() != null || parent.owner() != video.owner()) {
            throw ApiException.notFound();
        }
        return video;
    }

    private void recordVisit(long user, long id, Long shareId) {
        jdbc.update("""
                INSERT INTO view_footprint(user_id, target_kind, target_id, share_id, last_viewed_at)
                VALUES (?, 'VIDEO', ?, ?, UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE share_id = ?, last_viewed_at = GREATEST(last_viewed_at, UTC_TIMESTAMP(3))
                """, user, id, shareId, shareId);
    }

    private boolean isFavorite(long user, long id, boolean requireShare) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM video_favorite f JOIN teaching_video v ON v.id = f.target_id
                  LEFT JOIN video_share sh ON sh.id = f.share_id
                  WHERE f.user_id = ? AND f.target_id = ? AND (NOT ? OR %s))
                """.formatted(LIVE_SHARE), Boolean.class, user, id, requireShare));
    }
}
