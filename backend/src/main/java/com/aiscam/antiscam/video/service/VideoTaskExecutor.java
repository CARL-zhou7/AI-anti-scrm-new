package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.config.VideoProperties;
import com.aiscam.antiscam.video.VideoException;
import com.aiscam.antiscam.video.domain.RenderStatus;
import com.aiscam.antiscam.video.domain.ShareCheck;
import com.aiscam.antiscam.video.domain.TeachingVideo;
import com.aiscam.antiscam.video.domain.TeachingVideoRepository;
import com.aiscam.antiscam.video.domain.VideoKind;
import com.aiscam.antiscam.video.render.RenderedVideo;
import com.aiscam.antiscam.video.render.VideoRenderer;
import com.aiscam.antiscam.video.snapshot.FinalCutDraft;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshotProvider;
import com.aiscam.antiscam.video.storage.VideoObjectStore;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository.Claim;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Executes the two video domain jobs: render (build the real MP4 from the frozen snapshot) and share check (re-verify
 * the rendered revision before an anonymous link may be activated).
 *
 * <p>A claimed job owns a database lease and a lease generation. Before encoding starts the fence re-checks the lease
 * and marks the video RUNNING in one transaction; a heartbeat keeps the lease alive while FFmpeg blocks; and the final
 * result is published through a second fenced transaction that re-checks status, generation and lease before it writes
 * the object references. A worker whose lease expired can only delete the artifacts of its own generation - it can
 * never overwrite or delete a newer result.
 */
@Component
public class VideoTaskExecutor {
    public static final String RENDER_KIND = "VIDEO_RENDER";
    public static final String UPGRADE_KIND = "VIDEO_LAYOUT_V3";
    private static final String CURRENT_LAYOUT = "/layout3/";

    static boolean usesCurrentLayout(TeachingVideo video) {
        return video.getObjectRef() != null && video.getObjectRef().contains(CURRENT_LAYOUT);
    }
    public static final String SHARE_KIND = "VIDEO_SHARE_CHECK";
    private static final Logger log = LoggerFactory.getLogger(VideoTaskExecutor.class);

    private final DomainJobRepository jobs;
    private final TeachingVideoRepository videos;
    private final List<FinalCutSnapshotProvider> providers;
    private final VideoRenderer renderer;
    private final VideoObjectStore store;
    private final VideoShareCheck shareCheck;
    private final VideoProperties properties;
    private final ObjectMapper objectMapper;
    private final VideoJobFence fence;

    public VideoTaskExecutor(DomainJobRepository jobs, TeachingVideoRepository videos,
            List<FinalCutSnapshotProvider> providers, VideoRenderer renderer, VideoObjectStore store,
            VideoShareCheck shareCheck, VideoProperties properties, ObjectMapper objectMapper, VideoJobFence fence) {
        this.jobs = jobs;
        this.videos = videos;
        this.providers = providers;
        this.renderer = renderer;
        this.store = store;
        this.shareCheck = shareCheck;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.fence = fence;
    }

    /** Claims and processes up to one batch per kind; returns how many jobs were handed to the pipeline. */
    public int runOnce() {
        int processed = 0;
        for (Claim claim : jobs.claim(RENDER_KIND, properties.getBatch(), properties.getLeaseSeconds())) {
            processRender(claim);
            processed++;
        }
        for (Claim claim : jobs.claim(UPGRADE_KIND, 1, properties.getLeaseSeconds())) {
            processRender(claim);
            processed++;
        }
        for (Claim claim : jobs.claim(SHARE_KIND, properties.getBatch(), properties.getLeaseSeconds())) {
            processShareCheck(claim);
            processed++;
        }
        return processed;
    }

    private void processRender(Claim claim) {
        boolean upgrade = UPGRADE_KIND.equals(claim.kind());
        TeachingVideo video = videoFromBusinessKey(claim.businessKey());
        if (video == null || video.isDeleted()) {
            jobs.failedIfCurrent(claim, "VIDEO_MISSING");
            return;
        }
        String originalRef = video.getObjectRef();
        if (upgrade && (video.getRenderStatus() != RenderStatus.SUCCEEDED
                || video.getKind() != VideoKind.FULL || originalRef == null)) {
            jobs.failedIfCurrent(claim, "VIDEO_NOT_READY");
            return;
        }
        if (video.getRenderStatus() == RenderStatus.SUCCEEDED && (!upgrade || usesCurrentLayout(video))) {
            jobs.succeededIfCurrent(claim);
            return;
        }
        if (video.getRenderStatus() == RenderStatus.FAILED || video.getRenderStatus() == RenderStatus.CANCELLED) {
            jobs.failedIfCurrent(claim, "VIDEO_TERMINAL");
            return;
        }
        long videoId = video.getId();
        if (!(upgrade ? fence.renew(claim) : fence.begin(videoId, claim))) {
            log.info("render skipped: claim no longer owns the lease video={} generation={}", videoId,
                    claim.generation());
            return;
        }
        VideoLeaseGuard guard = new VideoLeaseGuard(fence, claim, properties);
        guard.start();
        Path work = null;
        List<String> written = new ArrayList<>();
        try {
            guard.requireValid();
            video = videos.findByIdAndDeletedAtIsNull(videoId).orElse(null);
            if (video == null || video.getRenderStatus() != (upgrade ? RenderStatus.SUCCEEDED : RenderStatus.RUNNING)
                    || (upgrade && !originalRef.equals(video.getObjectRef()))) {
                throw new VideoException("VIDEO_MISSING");
            }
            String generationPath = "g" + claim.generation();
            FinalCutSnapshot snapshot = readSnapshot(video);
            FinalCutSnapshotProvider provider = providerFor(snapshot);
            guard.requireValid();
            FinalCutDraft draft = provider.materialize(upgrade ? provider.forLayoutUpgrade(snapshot) : snapshot,
                    guard::stillValid);
            guard.requireValid();
            work = Path.of(properties.getWorkDir()).toAbsolutePath().normalize()
                    .resolve("render-" + videoId + "-" + generationPath + "-" + UUID.randomUUID());
            RenderedVideo rendered = renderer.render(draft, work, guard::stillValid);
            long revision = video.getRenderedRevision();
            String base = "videos/" + video.getSessionId() + "/r" + revision + CURRENT_LAYOUT
                    + (upgrade ? "upgrade-" : "") + generationPath + "/";
            guard.requireValid();
            String objectRef = store.write(base + "final.mp4", Files.readAllBytes(rendered.mp4()));
            written.add(objectRef);
            String subtitleRef = store.write(base + "final.srt", Files.readAllBytes(rendered.srt()));
            written.add(subtitleRef);
            String coverRef = store.write(base + "cover.png", Files.readAllBytes(rendered.cover()));
            written.add(coverRef);
            guard.requireValid();
            boolean published = upgrade
                    ? fence.replaceLayout(videoId, originalRef, objectRef, subtitleRef, coverRef, claim)
                    : fence.complete(videoId, (int) revision, video.getKind(), video.getSnapshotRef(), objectRef,
                            subtitleRef, coverRef, claim);
            if (!published) {
                deleteArtifacts(written);
                log.info("render result dropped: lease generation replaced video={} generation={}", videoId,
                        claim.generation());
            }
        } catch (VideoException failure) {
            if ("LEASE_LOST".equals(failure.code()) || !guard.stillValid()) {
                deleteArtifacts(written);
                log.info("render stopped after lease loss video={} generation={}", videoId, claim.generation());
            } else {
                deleteArtifacts(written);
                persistRenderFailure(claim, videoId, failure.code());
            }
        } catch (IOException failure) {
            deleteArtifacts(written);
            log.warn("video render io failure video={}", videoId, failure);
            persistRenderFailure(claim, videoId, "RENDER_IO_FAILED");
        } catch (RuntimeException failure) {
            deleteArtifacts(written);
            log.warn("video render failure video={}", videoId, failure);
            persistRenderFailure(claim, videoId, "RENDER_FAILED");
        } finally {
            guard.close();
            deleteRecursively(work);
        }
    }

    private void persistRenderFailure(Claim claim, long videoId, String code) {
        String persisted = boundedCode(code);
        if (UPGRADE_KIND.equals(claim.kind())) {
            if (claim.attempts() < properties.getRenderMaxAttempts()) jobs.retryIfCurrent(claim, 15, persisted);
            else jobs.failedIfCurrent(claim, persisted);
            return;
        }
        if (claim.attempts() < properties.getRenderMaxAttempts()) {
            if (!fence.retry(videoId, persisted, claim)) {
                log.info("render retry dropped: lease no longer current video={} generation={}", videoId,
                        claim.generation());
            }
        } else if (!fence.fail(videoId, persisted, true, claim)) {
            log.info("render failure dropped: lease no longer current video={} generation={}", videoId,
                    claim.generation());
        }
    }

    private void processShareCheck(Claim claim) {
        long videoId;
        int expectedRevision;
        try {
            String[] parts = claim.businessKey().split(":");
            videoId = Long.parseLong(parts[1]);
            expectedRevision = Integer.parseInt(parts[2].substring("rev".length()));
        } catch (RuntimeException malformed) {
            jobs.failedIfCurrent(claim, "JOB_KEY_INVALID");
            return;
        }
        TeachingVideo video = videos.findByIdAndDeletedAtIsNull(videoId).orElse(null);
        if (video == null || video.getRenderStatus() != RenderStatus.SUCCEEDED) {
            jobs.failedIfCurrent(claim, "VIDEO_MISSING");
            return;
        }
        if (video.getKind() != VideoKind.FULL) {
            jobs.failedIfCurrent(claim, "PARTIAL_NOT_SHAREABLE");
            return;
        }
        if (video.getShareCheck() == ShareCheck.PASSED && video.getShareCheckedRevision() != null
                && video.getShareCheckedRevision() == expectedRevision) {
            jobs.succeededIfCurrent(claim);
            return;
        }
        VideoLeaseGuard guard = new VideoLeaseGuard(fence, claim, properties);
        guard.start();
        try {
            guard.requireValid();
            FinalCutSnapshot snapshot = readSnapshot(video);
            FinalCutSnapshotProvider provider = providerFor(snapshot);
            VideoShareCheck.Outcome outcome = shareCheck.evaluate(snapshot, provider);
            guard.requireValid();
            if (!fence.shareChecked(videoId, expectedRevision, outcome.passed(), outcome.reason(), claim)) {
                log.info("share check outcome dropped: lease generation replaced video={} generation={}", videoId,
                        claim.generation());
            }
        } catch (VideoException failure) {
            if ("LEASE_LOST".equals(failure.code()) || !guard.stillValid()) {
                log.info("share check stopped after lease loss video={} generation={}", videoId, claim.generation());
            } else {
                retryOrFailCheck(claim, failure.code());
            }
        } catch (IOException failure) {
            log.warn("share check io failure video={}", videoId, failure);
            retryOrFailCheck(claim, "SHARE_CHECK_IO_FAILED");
        } catch (RuntimeException failure) {
            log.warn("share check failure video={}", videoId, failure);
            retryOrFailCheck(claim, "SHARE_CHECK_FAILED");
        } finally {
            guard.close();
        }
    }

    private void retryOrFailCheck(Claim claim, String code) {
        String persisted = boundedCode(code);
        if (claim.attempts() < properties.getRenderMaxAttempts()) {
            if (!jobs.retryIfCurrent(claim, 15, persisted)) {
                log.info("share check retry dropped: lease no longer current job={} generation={}", claim.id(),
                        claim.generation());
            }
        } else if (!jobs.failedIfCurrent(claim, persisted)) {
            log.info("share check failure dropped: lease no longer current job={} generation={}", claim.id(),
                    claim.generation());
        }
    }

    /** domain_job.last_error_code and teaching_video.failure_reason are both VARCHAR(64). */
    static String boundedCode(String code) {
        if (code == null || code.isBlank()) return "VIDEO_FAILED";
        return code.length() > 64 ? code.substring(0, 64) : code;
    }

    private TeachingVideo videoFromBusinessKey(String key) {
        if (key == null || !key.startsWith("video:")) return null;
        try {
            return videos.findById(Long.parseLong(key.substring("video:".length()))).orElse(null);
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    private FinalCutSnapshot readSnapshot(TeachingVideo video) throws IOException {
        byte[] bytes = store.read(video.getSnapshotRef());
        if (!MessageDigest.isEqual(sha256(bytes), video.getSnapshotHash())) {
            throw new VideoException("SNAPSHOT_HASH_MISMATCH");
        }
        FinalCutSnapshot snapshot = objectMapper.readValue(bytes, FinalCutSnapshot.class);
        if (!FinalCutSnapshot.SCHEMA.equals(snapshot.schemaVersion())) {
            throw new VideoException("SNAPSHOT_SCHEMA");
        }
        return snapshot;
    }

    private FinalCutSnapshotProvider providerFor(FinalCutSnapshot snapshot) {
        return providers.stream()
                .filter(provider -> provider.mode().equals(snapshot.sourceModule()))
                .findFirst()
                .orElseThrow(() -> new VideoException("PROVIDER_MISSING"));
    }

    static String shareBusinessKey(long videoId, int revision) {
        return "video:" + videoId + ":rev" + revision;
    }

    private void deleteArtifacts(List<String> refs) {
        for (String ref : refs) {
            try {
                store.delete(ref);
            } catch (RuntimeException ignored) {
                // Artifacts of a lost generation are never referenced; deletion is best effort.
            }
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best effort work directory cleanup
                }
            });
        } catch (IOException ignored) {
            // best effort work directory cleanup
        }
    }
}
