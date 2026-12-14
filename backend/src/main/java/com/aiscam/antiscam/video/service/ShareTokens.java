package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.config.VideoProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Derives anonymous share tokens from a per-video nonce, the video id and the rendered revision.
 *
 * <p>Only the token digest is persisted (see {@code video_share.token_hash}); the nonce plus derivation inputs let an
 * idempotent replay re-derive exactly the same link without ever storing it. A configured HMAC secret keeps links valid
 * across restarts; without one every JVM gets a random key and existing links cannot be re-derived for replay.
 */
@Component
public class ShareTokens {
    private static final int NONCE_BYTES = 16;
    private static final String BASE64URL = "[A-Za-z0-9_-]{32,256}";

    private final byte[] secret;
    private final SecureRandom random = new SecureRandom();

    public ShareTokens(VideoProperties properties) {
        String configured = properties.getShareSecret();
        if (configured == null || configured.isBlank()) {
            byte[] generated = new byte[32];
            new SecureRandom().nextBytes(generated);
            this.secret = generated;
        } else {
            this.secret = configured.getBytes(StandardCharsets.UTF_8);
        }
    }

    public byte[] newNonce() {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        return nonce;
    }

    public String derive(long videoId, int revision, byte[] nonce) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update(nonce);
            mac.update(ByteBuffer.allocate(Long.BYTES).putLong(videoId).array());
            mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(revision).array());
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("share token derivation unavailable", e);
        }
    }

    public byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("share token digest unavailable", e);
        }
    }

    public boolean isWellFormed(String token) {
        return token != null && token.matches(BASE64URL);
    }

    public String hashHex(String token) {
        byte[] digest = hash(token);
        StringBuilder text = new StringBuilder(digest.length * 2);
        for (byte value : digest) text.append(String.format("%02x", value));
        return text.toString();
    }
}
