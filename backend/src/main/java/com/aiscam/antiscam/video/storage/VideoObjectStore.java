package com.aiscam.antiscam.video.storage;

import com.aiscam.antiscam.video.VideoException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Private, content-addressed-by-path object store for final cuts. Files are never web-served directly. */
@Component
public class VideoObjectStore {
    private final Path root;

    public VideoObjectStore(@Value("${app.video.store-dir:var/video-store}") Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** Atomically writes one object and returns its relative reference. */
    public String write(String relativePath, byte[] bytes) {
        Path target = resolve(relativePath);
        try {
            Files.createDirectories(target.getParent());
            Path temporary = Files.createTempFile(target.getParent(), "video-", ".tmp");
            try {
                Files.write(temporary, bytes);
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            return relativePath;
        } catch (IOException ex) {
            throw new VideoException("STORE_WRITE_FAILED", ex);
        }
    }

    /** Resolves an existing object for streaming; missing or invalid references fail as MEDIA_MISSING. */
    public Path requireFile(String relativePath) {
        Path path = resolve(relativePath);
        if (!Files.isRegularFile(path)) throw new VideoException("MEDIA_MISSING");
        return path;
    }

    public byte[] read(String relativePath) {
        try {
            return Files.readAllBytes(requireFile(relativePath));
        } catch (IOException ex) {
            throw new VideoException("MEDIA_MISSING", ex);
        }
    }

    public boolean exists(String relativePath) {
        return relativePath != null && !relativePath.isBlank() && Files.isRegularFile(resolve(relativePath));
    }

    public void delete(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) return;
        try {
            Files.deleteIfExists(resolve(relativePath));
        } catch (IOException ignored) {
            // Purge is best effort here; access control never depends on the bytes being gone.
        }
    }

    public void purgeSession(long sessionId) {
        Path directory = resolve("videos/" + sessionId);
        if (Files.notExists(directory)) return;
        try (var files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
        } catch (IOException failure) {
            throw new VideoException("STORE_PURGE_FAILED", failure);
        }
    }

    private Path resolve(String relativePath) {
        if (relativePath == null || relativePath.isBlank() || relativePath.length() > 255
                || relativePath.startsWith("/") || relativePath.startsWith("\\")
                || !relativePath.matches("[A-Za-z0-9._/-]+") || relativePath.contains("..")) {
            throw new VideoException("STORE_PATH_INVALID");
        }
        Path path = root.resolve(relativePath).normalize();
        if (!path.startsWith(root)) throw new VideoException("STORE_PATH_INVALID");
        return path;
    }
}
