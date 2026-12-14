package com.aiscam.antiscam.video.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiscam.antiscam.config.VideoProperties;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ShareTokensTest {
    private static ShareTokens tokens() {
        VideoProperties properties = new VideoProperties();
        properties.setShareSecret("unit-test-share-secret");
        return new ShareTokens(properties);
    }

    @Test
    void derivesStableOpaqueTokensForTheSameRevision() {
        ShareTokens tokens = tokens();
        byte[] nonce = new byte[16];
        String first = tokens.derive(42L, 1, nonce);
        String second = tokens.derive(42L, 1, nonce);
        assertThat(first).isEqualTo(second);
        assertThat(first).matches("[A-Za-z0-9_-]{32,256}");
        assertThat(tokens.isWellFormed(first)).isTrue();
        assertThat(tokens.derive(42L, 2, nonce)).isNotEqualTo(first);
        assertThat(tokens.derive(43L, 1, nonce)).isNotEqualTo(first);
    }

    @Test
    void storesOnlyASha256DigestThatCanBeCompared() {
        ShareTokens tokens = tokens();
        String token = tokens.derive(7L, 3, tokens.newNonce());
        assertThat(tokens.hash(token)).hasSize(32);
        assertThat(tokens.hashHex(token)).hasSize(64);
        assertThat(tokens.hash(token)).isNotEqualTo(token.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void rejectsMalformedTokens() {
        ShareTokens tokens = tokens();
        assertThat(tokens.isWellFormed(null)).isFalse();
        assertThat(tokens.isWellFormed("short")).isFalse();
        assertThat(tokens.isWellFormed("has space in the token that should never appear")).isFalse();
    }
}
