package com.aiscam.antiscam.volunteer.submission;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Stores private uploads under a non-public directory keyed by content hash. */
@Component
class VoiceAudioStore {
    private final Path root;

    VoiceAudioStore(@Value("${app.content.voice-store:var/voice}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @PostConstruct
    void create() throws IOException {
        Files.createDirectories(root);
    }

    String store(byte[] bytes, String extension) {
        String name = hash(bytes) + "." + extension;
        Path target = root.resolve(name).normalize();
        if (!target.startsWith(root)) throw new IllegalStateException("Invalid voice store path");
        try {
            Path temp = Files.createTempFile(root, "upload-", ".tmp");
            Files.write(temp, bytes, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return name;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to store voice upload", ex);
        }
    }

    Path path(String ref) {
        if (ref == null || !ref.matches("[0-9a-f]{64}[.](mp3|m4a|wav|webm)")) {
            throw new IllegalStateException("Invalid voice reference");
        }
        Path path = root.resolve(ref).normalize();
        if (!path.startsWith(root)) throw new IllegalStateException("Invalid voice reference");
        return path;
    }

    static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
