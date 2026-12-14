package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.config.VideoProperties;
import com.aiscam.antiscam.content.page.PageQuery;
import com.aiscam.antiscam.simulation.domain.SimulationSession;
import com.aiscam.antiscam.simulation.domain.SimulationSessionRepository;
import com.aiscam.antiscam.simulation.domain.SimulationStatus;
import com.aiscam.antiscam.video.domain.RenderStatus;
import com.aiscam.antiscam.video.domain.ShareCheck;
import com.aiscam.antiscam.video.domain.ShareStatus;
import com.aiscam.antiscam.video.domain.TeachingVideo;
import com.aiscam.antiscam.video.domain.TeachingVideoRepository;
import com.aiscam.antiscam.video.domain.VideoKind;
import com.aiscam.antiscam.video.domain.VideoShare;
import com.aiscam.antiscam.video.domain.VideoShareRepository;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshotProvider;
import com.aiscam.antiscam.video.storage.VideoObjectStore;
import com.aiscam.antiscam.video.web.VideoViews;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

/**
 * Owner-facing video lifecycle: on-demand generation from a frozen final-cut snapshot, private playback, anonymous
 * sharing gated by a share check, revocation and soft deletion.
 *
 * <p>The service only knows the module-neutral {@link FinalCutSnapshotProvider} seam; WATCH supplies the snapshot today
 * and REVERSE can plug a second provider later without touching this class, the endpoints or the summary page.
 */
@Service
public class VideoService {
    public record VideoResult(VideoViews.Video video, int httpStatus) {}
    public record ShareResult(Object payload, int httpStatus) {}
    public record MediaFile(Path path, long length) {}

    private static final String GENERATE_OPERATION = "POST /videos";
    private static final String SHARE_OPERATION = "POST /videos/shares";

    private final SimulationSessionRepository sessions;
    private final TeachingVideoRepository videos;
    private final VideoShareRepository shares;
    private final List<FinalCutSnapshotProvider> providers;
    private final DomainJobRepository jobs;
    private final VideoObjectStore store;
    private final VideoCommandRepository commands;
    private final ShareTokens tokens;
    private final VideoProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final PersonalAssetLifecycle lifecycle;

    public VideoService(SimulationSessionRepository sessions,
            TeachingVideoRepository videos, VideoShareRepository shares, List<FinalCutSnapshotProvider> providers,
            DomainJobRepository jobs, VideoObjectStore store, VideoCommandRepository commands, ShareTokens tokens,
            VideoProperties properties, ObjectMapper objectMapper, Clock clock, PersonalAssetLifecycle lifecycle) {
        this.sessions = sessions;
        this.videos = videos;
        this.shares = shares;
        this.providers = providers;
        this.jobs = jobs;
        this.store = store;
        this.commands = commands;
        this.tokens = tokens;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.lifecycle = lifecycle;
    }

    /**
     * Starts on-demand generation for a completed rehearsal only. Never records a video automatically: only this
     * explicit call (one per session) may enqueue a render job. Replays with the same request key, or a repeated click
     * without a key, return the existing row.
     */
    @Transactional
    public VideoResult generate(long userId, String sessionIdRaw, String requestKey) {
        long sessionId = PageQuery.id(sessionIdRaw);
        SimulationSession session = sessions.lockById(sessionId)
                .filter(value -> value.getUserId() == userId && !value.isDeleted())
                .orElseThrow(ApiException::notFound);
        if (session.isReverse()) throw new ApiException(409, "MODE_CONFLICT", "反向演绎不支持视频导出");
        if (session.getStatus() != SimulationStatus.FINISHED) {
            throw new ApiException(409, "STATE_CONFLICT", session.getStatus() == SimulationStatus.RUNNING
                    ? "演练尚未结束，暂时不能生成视频" : "只有完整结束的演练才能生成视频");
        }
        VideoKind kind = VideoKind.FULL;
        String actor = actor(userId);
        byte[] requestHash = sha256("generate:" + sessionId);
        Optional<VideoCommandRepository.Receipt> receipt = commands.find(actor, GENERATE_OPERATION, requestKey);
        if (receipt.isPresent()) {
            if (!MessageDigest.isEqual(requestHash, receipt.get().requestHash())) throw idempotencyConflict();
            return existingResult(receipt.get().resultRef());
        }
        Optional<TeachingVideo> existing = videos.findBySessionId(sessionId);
        if (existing.isPresent()) {
            if (existing.get().isDeleted()) throw new ApiException(409, "STATE_CONFLICT", "请从回收站恢复本场视频");
            commands.remember(actor, GENERATE_OPERATION, requestKey, requestHash,
                    videoRef(existing.get()), clock.instant());
            return result(existing.get());
        }
        FinalCutSnapshotProvider provider = providers.stream()
                .filter(candidate -> candidate.supports(session))
                .findFirst()
                .orElseThrow(() -> new ApiException(409, "STATE_CONFLICT", "本场演绎暂不支持生成视频"));
        FinalCutSnapshot snapshot = provider.snapshot(session, kind);
        byte[] snapshotBytes = serialize(snapshot);
        byte[] snapshotHash = sha256(snapshotBytes);
        String snapshotRef = store.write("videos/" + sessionId + "/r1/snapshot.json", snapshotBytes);
        TeachingVideo video = TeachingVideo.queue(sessionId, userId, kind, snapshotRef, snapshotHash,
                FinalCutSnapshot.LABEL, clock.instant());
        video = videos.saveAndFlush(video);
        jobs.enqueue(VideoTaskExecutor.RENDER_KIND, videoRef(video), snapshotRef, clock.instant());
        commands.remember(actor, GENERATE_OPERATION, requestKey, requestHash, videoRef(video), clock.instant());
        return result(video);
    }

    /** Owner-requested replacement. The existing media stays live until the separate job succeeds. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VideoResult upgradeLayout(long userId, String videoIdRaw) {
        TeachingVideo video = lockOwned(userId, videoIdRaw);
        if (!canUpgradeLayout(video)) return result(video);
        Instant now = clock.instant();
        String key = videoRef(video);
        if (!jobs.requeueFailed(VideoTaskExecutor.UPGRADE_KIND, key, now)) {
            jobs.enqueue(VideoTaskExecutor.UPGRADE_KIND, key, video.getSnapshotRef(), now);
        }
        return new VideoResult(view(video), 202);
    }

    private boolean canUpgradeLayout(TeachingVideo video) {
        return video.getRenderStatus() == RenderStatus.SUCCEEDED && video.getKind() == VideoKind.FULL
                && video.getObjectRef() != null && !VideoTaskExecutor.usesCurrentLayout(video);
    }

    /** Explicit retry after a failed render. Queued/running repeats are idempotent. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VideoResult retry(long userId, String videoIdRaw) {
        TeachingVideo video = lockOwned(userId, videoIdRaw);
        if (video.getRenderStatus() == RenderStatus.SUCCEEDED) {
            throw new ApiException(409, "STATE_CONFLICT", "视频已生成，无需重试");
        }
        if (video.getRenderStatus() == RenderStatus.FAILED || video.getRenderStatus() == RenderStatus.CANCELLED) {
            Instant now = clock.instant();
            video.requeue(now);
            videos.save(video);
            if (!jobs.requeueFailed(VideoTaskExecutor.RENDER_KIND, videoRef(video), now)) {
                jobs.enqueue(VideoTaskExecutor.RENDER_KIND, videoRef(video), video.getSnapshotRef(), now);
            }
        }
        return result(video);
    }

    @Transactional(readOnly = true)
    public VideoViews.Video view(long userId, String videoIdRaw) {
        return view(owned(userId, videoIdRaw));
    }

    /** Used by the summary page: the current owner-visible video of one session, if any. */
    @Transactional(readOnly = true)
    public Optional<VideoViews.Video> viewForSession(long sessionId) {
        return videos.findBySessionIdAndDeletedAtIsNull(sessionId).map(this::view);
    }

    @Transactional(readOnly = true)
    public MediaFile ownerMedia(long userId, String videoIdRaw) {
        TeachingVideo video = owned(userId, videoIdRaw);
        if (video.getRenderStatus() != RenderStatus.SUCCEEDED || video.getObjectRef() == null) {
            throw new ApiException(409, "VIDEO_NOT_READY", "视频尚未生成");
        }
        Path path = store.requireFile(video.getObjectRef());
        return new MediaFile(path, VideoMediaSize.size(path));
    }

    /**
     * Creates or replays the single anonymous link of a shareable video. While the share check is still running the same
     * request key returns a pending envelope, and after it passes the very same key returns the activated link.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ShareResult share(long userId, String videoIdRaw, String requestKey) {
        TeachingVideo video = lockOwned(userId, videoIdRaw);
        Instant now = clock.instant();
        if (video.getRenderStatus() != RenderStatus.SUCCEEDED || !store.exists(video.getObjectRef())) {
            throw new ApiException(409, "VIDEO_NOT_READY", "视频尚未生成完成");
        }
        if (video.getKind() != VideoKind.FULL) {
            throw new ApiException(409, "SHARE_NOT_ALLOWED", "未完成演练只能本人观看，不能分享");
        }
        if (video.getShareCheck() == ShareCheck.REJECTED) {
            throw new ApiException(409, "SHARE_NOT_ALLOWED", "该视频未通过分享检查，不能分享");
        }
        String actor = actor(userId);
        byte[] requestHash = sha256("share:" + video.getId() + ":" + video.getRenderedRevision());
        Optional<VideoCommandRepository.Receipt> receipt = commands.find(actor, SHARE_OPERATION, requestKey);
        if (receipt.isPresent()) {
            if (!MessageDigest.isEqual(requestHash, receipt.get().requestHash())) throw idempotencyConflict();
            VideoShare previous = shareFromRef(receipt.get().resultRef(), video.getId());
            if (previous != null) return replay(video, previous);
        }
        byte[] nonce = tokens.newNonce();
        String token = tokens.derive(video.getId(), video.getRenderedRevision(), nonce);
        VideoShare share = VideoShare.pending(video.getId(), video.getRenderedRevision(), tokens.hash(token), nonce, now);
        boolean checkPassed = shareCheckPassed(video);
        if (checkPassed) share.activate(video.getRenderedRevision(), now);
        share = shares.saveAndFlush(share);
        commands.remember(actor, SHARE_OPERATION, requestKey, requestHash, shareRef(share), now);
        if (checkPassed) return new ShareResult(new VideoViews.Share(shareId(share), url(token)), 201);
        String jobKey = VideoTaskExecutor.shareBusinessKey(video.getId(), video.getRenderedRevision());
        if (!jobs.requeueFailed(VideoTaskExecutor.SHARE_KIND, jobKey, now)) {
            jobs.enqueue(VideoTaskExecutor.SHARE_KIND, jobKey, video.getSnapshotRef(), now);
        }
        return new ShareResult(new VideoViews.Pending(videoId(video), ShareCheck.PENDING.name()), 202);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean revokeShare(long userId, String videoIdRaw, String shareIdRaw) {
        TeachingVideo video = lockOwned(userId, videoIdRaw);
        VideoShare share = shares.findByIdAndVideoId(PageQuery.id(shareIdRaw), video.getId())
                .orElseThrow(ApiException::notFound);
        if (share.getStatus() != ShareStatus.REVOKED) {
            share.revoke(clock.instant());
            shares.save(share);
        }
        return true;
    }

    @Transactional(readOnly = true)
    public VideoViews.PublicVideo publicView(String token) {
        Published published = published(token);
        return new VideoViews.PublicVideo(published.video().getLabel(), true, publicMediaUrl(token),
                shareId(published.share()), videoId(published.video()));
    }

    @Transactional(readOnly = true)
    public MediaFile publicMedia(String token) {
        Published published = published(token);
        Path path = store.requireFile(published.video().getObjectRef());
        return new MediaFile(path, VideoMediaSize.size(path));
    }

    // ------------------------------------------------------------------ helpers

    private VideoResult existingResult(String ref) {
        long id = refId(ref, "video:");
        TeachingVideo video = videos.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new ApiException(409, "STATE_CONFLICT", "视频记录已不存在"));
        return result(video);
    }

    private ShareResult replay(TeachingVideo video, VideoShare share) {
        if (expired(share)) throw new ApiException(409, "STATE_CONFLICT", "该分享已过期，请重新发起分享");
        String token = tokens.derive(share.getVideoId(), share.getVideoRevision(), share.getTokenNonce());
        if (!MessageDigest.isEqual(tokens.hash(token), share.getTokenHash())) {
            throw new ApiException(409, "STATE_CONFLICT", "该分享凭据无法重发，请重新发起分享");
        }
        if (share.getStatus() == ShareStatus.ACTIVE) {
            published(share);
            return new ShareResult(new VideoViews.Share(shareId(share), url(token)), 200);
        }
        if (share.getStatus() == ShareStatus.PENDING) {
            if (shareCheckPassed(video)) {
                share.activate(video.getRenderedRevision(), clock.instant());
                shares.save(share);
                return new ShareResult(new VideoViews.Share(shareId(share), url(token)), 200);
            }
            return new ShareResult(new VideoViews.Pending(videoId(video), ShareCheck.PENDING.name()), 202);
        }
        throw new ApiException(409, "STATE_CONFLICT", "该分享已撤回，请重新发起分享");
    }

    Published published(String token) {
        if (!tokens.isWellFormed(token)) throw ApiException.notFound();
        VideoShare share = shares.findByTokenHash(tokens.hash(token))
                .orElseThrow(ApiException::notFound);
        return published(share);
    }

    Published published(VideoShare share) {
        if (share.getStatus() != ShareStatus.ACTIVE || share.getShareCheck() != ShareCheck.PASSED || expired(share)) {
            throw ApiException.notFound();
        }
        TeachingVideo video = videos.findByIdAndDeletedAtIsNull(share.getVideoId()).orElseThrow(ApiException::notFound);
        if (!parentVisible(video) || video.getKind() != VideoKind.FULL || video.getRenderStatus() != RenderStatus.SUCCEEDED
                || video.getShareCheck() != ShareCheck.PASSED
                || !store.exists(video.getObjectRef())
                || video.getShareCheckedRevision() == null
                || video.getShareCheckedRevision() != share.getVideoRevision()
                || video.getRenderedRevision() != share.getVideoRevision()) {
            throw ApiException.notFound();
        }
        return new Published(share, video);
    }

    private boolean expired(VideoShare share) {
        return share.getExpiresAt() != null && !PersonalAssetLifecycle.instant(lifecycle.now()).isBefore(share.getExpiresAt());
    }

    private boolean shareCheckPassed(TeachingVideo video) {
        return video.getShareCheck() == ShareCheck.PASSED
                && video.getShareCheckedRevision() != null
                && video.getShareCheckedRevision() == video.getRenderedRevision();
    }

    private VideoShare shareFromRef(String ref, long videoId) {
        return shares.findByIdAndVideoId(refId(ref, "share:"), videoId).orElse(null);
    }

    private TeachingVideo lockOwned(long userId, String idRaw) {
        long id = PageQuery.id(idRaw);
        var parent = lifecycle.lockParent(PersonalAssetLifecycle.Kind.VIDEO, id);
        if (parent.deletedAt() != null || parent.owner() != userId) throw ApiException.notFound();
        lifecycle.lockVideoRow(id);
        return owned(userId, idRaw);
    }

    private TeachingVideo owned(long userId, String idRaw) {
        TeachingVideo video = videos.findByIdAndDeletedAtIsNull(PageQuery.id(idRaw))
                .filter(value -> value.getOwnerId() == userId)
                .filter(this::parentVisible)
                .orElseThrow(ApiException::notFound);
        return video;
    }

    private boolean parentVisible(TeachingVideo video) {
        return sessions.findById(video.getSessionId())
                .filter(session -> !session.isDeleted() && !session.isReverse()
                        && session.getUserId() == video.getOwnerId()).isPresent();
    }

    private VideoResult result(TeachingVideo video) {
        int httpStatus = video.getRenderStatus() == RenderStatus.QUEUED
                || video.getRenderStatus() == RenderStatus.RUNNING ? 202 : 200;
        return new VideoResult(view(video), httpStatus);
    }

    private VideoViews.Video view(TeachingVideo video) {
        String mediaUrl = video.getRenderStatus() == RenderStatus.SUCCEEDED
                ? "/anti.scam/v1/videos/" + video.getId() + "/media" : null;
        String failureReason = video.getRenderStatus() == RenderStatus.FAILED ? video.getFailureReason() : null;
        String upgrade = canUpgradeLayout(video) ? Optional.ofNullable(
                jobs.status(VideoTaskExecutor.UPGRADE_KIND, videoRef(video))).orElse("AVAILABLE") : null;
        return new VideoViews.Video(videoId(video), Long.toString(video.getSessionId()), video.getKind().name(),
                video.getRenderStatus().name(), video.getShareCheck().name(), video.getLabel(), mediaUrl,
                failureReason, upgrade, VideoTaskExecutor.usesCurrentLayout(video) ? 3 : null);
    }

    private byte[] serialize(FinalCutSnapshot snapshot) {
        try {
            return objectMapper.writeValueAsBytes(snapshot);
        } catch (IOException failure) {
            throw new IllegalStateException("final-cut snapshot serialization failed", failure);
        }
    }

    private static long refId(String ref, String prefix) {
        if (ref == null || !ref.startsWith(prefix)) throw ApiException.notFound();
        try {
            return Long.parseLong(ref.substring(prefix.length()));
        } catch (NumberFormatException malformed) {
            throw ApiException.notFound();
        }
    }

    private static String videoId(TeachingVideo video) { return Long.toString(video.getId()); }
    private static String shareId(VideoShare share) { return Long.toString(share.getId()); }
    private static String videoRef(TeachingVideo video) { return "video:" + video.getId(); }
    private static String shareRef(VideoShare share) { return "share:" + share.getId(); }
    private static String url(String token) { return "/anti.scam/v1/shared-videos/" + token; }
    private static String publicMediaUrl(String token) { return "/anti.scam/v1/shared-videos/" + token + "/media"; }
    private static String actor(long userId) { return "USER:" + userId; }

    private static ApiException idempotencyConflict() {
        return new ApiException(409, "IDEMPOTENCY_CONFLICT", "该请求编号已用于其他视频操作");
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    record Published(VideoShare share, TeachingVideo video) {}

    /** Kept separate so the tiny helper stays testable and the media math matches the file on disk. */
    static final class VideoMediaSize {
        private VideoMediaSize() {}

        static long size(Path path) {
            try {
                return java.nio.file.Files.size(path);
            } catch (IOException failure) {
                throw ApiException.notFound();
            }
        }
    }
}
