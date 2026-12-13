package com.aiscam.antiscam.video.domain;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * One anonymous share credential for one video revision. The database stores only the token digest plus the random
 * nonce and derivation inputs, so the same link can be re-derived for an idempotent replay without storing secrets.
 */
@Entity
@Table(name = "video_share")
public class VideoShare {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "video_id", nullable = false)
    private Long videoId;
    @Column(name = "token_hash", nullable = false, columnDefinition = "binary(32)")
    private byte[] tokenHash;
    @Column(name = "token_nonce", nullable = false, columnDefinition = "binary(16)")
    private byte[] tokenNonce;
    @Column(name = "video_revision", nullable = false, columnDefinition = "int unsigned")
    private Integer videoRevision;
    @Enumerated(EnumType.STRING) @Column(name = "status", nullable = false, length = 16)
    private ShareStatus status;
    @Enumerated(EnumType.STRING) @Column(name = "share_check", nullable = false, length = 16)
    private ShareCheck shareCheck;
    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "datetime(3)")
    private Instant createdAt;
    @Column(name = "activated_at", columnDefinition = "datetime(3)")
    private Instant activatedAt;
    @Column(name = "revoked_at", columnDefinition = "datetime(3)")
    private Instant revokedAt;
    @Column(name = "expires_at", columnDefinition = "datetime(3)")
    private Instant expiresAt;

    protected VideoShare() {}

    public static VideoShare pending(long videoId, int videoRevision, byte[] tokenHash, byte[] tokenNonce, Instant now) {
        VideoShare share = new VideoShare();
        share.videoId = videoId;
        share.videoRevision = videoRevision;
        share.tokenHash = tokenHash;
        share.tokenNonce = tokenNonce;
        share.status = ShareStatus.PENDING;
        share.shareCheck = ShareCheck.PENDING;
        share.createdAt = now;
        return share;
    }

    public Long getId() { return id; }
    public long getVideoId() { return videoId; }
    public byte[] getTokenHash() { return tokenHash; }
    public byte[] getTokenNonce() { return tokenNonce; }
    public int getVideoRevision() { return videoRevision; }
    public ShareStatus getStatus() { return status; }
    public ShareCheck getShareCheck() { return shareCheck; }
    public Instant getExpiresAt() { return expiresAt; }

    public void activate(int checkedRevision, Instant now) {
        this.status = ShareStatus.ACTIVE;
        this.shareCheck = ShareCheck.PASSED;
        this.activatedAt = now;
        this.videoRevision = checkedRevision;
    }

    public void reject(Instant now) {
        this.status = ShareStatus.REJECTED;
        this.shareCheck = ShareCheck.REJECTED;
    }

    public void revoke(Instant now) {
        this.status = ShareStatus.REVOKED;
        this.revokedAt = now;
    }

    public boolean isActive() { return status == ShareStatus.ACTIVE; }
}
