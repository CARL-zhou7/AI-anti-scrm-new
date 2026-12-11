package com.aiscam.antiscam.video.domain;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * One generated final cut per session ({@code uq_teaching_video_session}). Private object storage keeps the MP4,
 * SRT, cover and snapshot; this row only stores relative references and hashes. No column ever stores session text.
 */
@Entity
@Table(name = "teaching_video")
public class TeachingVideo {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "session_id", nullable = false)
    private Long sessionId;
    @Column(name = "owner_id", nullable = false)
    private Long ownerId;
    @Enumerated(EnumType.STRING) @Column(name = "kind", nullable = false, length = 16)
    private VideoKind kind;
    @Column(name = "rendered_revision", nullable = false, columnDefinition = "int unsigned")
    private Integer renderedRevision;
    @Enumerated(EnumType.STRING) @Column(name = "render_status", nullable = false, length = 16)
    private RenderStatus renderStatus;
    @Column(name = "snapshot_ref", nullable = false, length = 255)
    private String snapshotRef;
    @Column(name = "snapshot_hash", nullable = false, columnDefinition = "binary(32)")
    private byte[] snapshotHash;
    @Column(name = "object_ref", length = 255)
    private String objectRef;
    @Column(name = "subtitle_ref", length = 255)
    private String subtitleRef;
    @Column(name = "cover_ref", length = 255)
    private String coverRef;
    @Enumerated(EnumType.STRING) @Column(name = "share_check", nullable = false, length = 16)
    private ShareCheck shareCheck = ShareCheck.PENDING;
    @Column(name = "share_checked_revision", columnDefinition = "int unsigned")
    private Integer shareCheckedRevision;
    @Column(name = "label", nullable = false, length = 64)
    private String label;
    @Column(name = "failure_reason", length = 64)
    private String failureReason;
    @Column(name = "row_version", nullable = false, columnDefinition = "int unsigned")
    private int rowVersion;
    @Column(name = "deleted_at", columnDefinition = "datetime(3)")
    private Instant deletedAt;
    @Column(name = "purge_at", columnDefinition = "datetime(3)")
    private Instant purgeAt;
    @Column(name = "deletion_batch", length = 64)
    private String deletionBatch;
    @Column(name = "delete_origin", length = 16)
    private String deleteOrigin;
    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "datetime(3)")
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false, columnDefinition = "datetime(3)")
    private Instant updatedAt;

    protected TeachingVideo() {}

    private TeachingVideo(long sessionId, long ownerId, VideoKind kind, String snapshotRef, byte[] snapshotHash,
            String label, Instant now) {
        this.sessionId = sessionId;
        this.ownerId = ownerId;
        this.kind = kind;
        this.renderedRevision = 1;
        this.renderStatus = RenderStatus.QUEUED;
        this.snapshotRef = snapshotRef;
        this.snapshotHash = snapshotHash;
        this.shareCheck = ShareCheck.PENDING;
        this.label = label;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static TeachingVideo queue(long sessionId, long ownerId, VideoKind kind, String snapshotRef,
            byte[] snapshotHash, String label, Instant now) {
        return new TeachingVideo(sessionId, ownerId, kind, snapshotRef, snapshotHash, label, now);
    }

    public Long getId() { return id; }
    public long getSessionId() { return sessionId; }
    public long getOwnerId() { return ownerId; }
    public VideoKind getKind() { return kind; }
    public int getRenderedRevision() { return renderedRevision; }
    public RenderStatus getRenderStatus() { return renderStatus; }
    public String getSnapshotRef() { return snapshotRef; }
    public byte[] getSnapshotHash() { return snapshotHash; }
    public String getObjectRef() { return objectRef; }
    public String getSubtitleRef() { return subtitleRef; }
    public String getCoverRef() { return coverRef; }
    public ShareCheck getShareCheck() { return shareCheck; }
    public Integer getShareCheckedRevision() { return shareCheckedRevision; }
    public String getLabel() { return label; }
    public String getFailureReason() { return failureReason; }
    public int getRowVersion() { return rowVersion; }
    public boolean isDeleted() { return deletedAt != null; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void markRunning(Instant now) {
        renderStatus = RenderStatus.RUNNING;
        failureReason = null;
        updatedAt = now;
    }

    /** Queues a retry of the same revision after a transient render failure. */
    public void requeue(Instant now) {
        renderStatus = RenderStatus.QUEUED;
        failureReason = null;
        updatedAt = now;
    }

    public void markSucceeded(String objectRef, String subtitleRef, String coverRef, Instant now) {
        this.renderStatus = RenderStatus.SUCCEEDED;
        this.objectRef = objectRef;
        this.subtitleRef = subtitleRef;
        this.coverRef = coverRef;
        this.failureReason = null;
        this.updatedAt = now;
    }

    public void markFailed(String failureReason, Instant now) {
        this.renderStatus = RenderStatus.FAILED;
        this.failureReason = failureReason;
        this.updatedAt = now;
    }

    public void markCancelled(Instant now) {
        this.renderStatus = RenderStatus.CANCELLED;
        this.updatedAt = now;
    }

    public void markShareChecked(ShareCheck check, int revision, Instant now) {
        this.shareCheck = check;
        this.shareCheckedRevision = revision;
        this.updatedAt = now;
    }

    public void softDelete(Instant now, Instant purgeAt, String origin) {
        this.deletedAt = now;
        this.purgeAt = purgeAt;
        this.deleteOrigin = origin;
        this.updatedAt = now;
    }

    public void bumpRowVersion() { this.rowVersion++; }
}
