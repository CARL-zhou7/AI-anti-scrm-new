package com.aiscam.antiscam.video.web;

import com.aiscam.antiscam.config.VideoProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * Streams a private or anonymous MP4 with standard {@code Range}/{@code 206} semantics. Only single byte ranges are
 * served (a browser/player always asks for one); unsatisfiable or malformed ranges answer {@code 416} with
 * {@code Content-Range: bytes *}{@code /length} so a revoked or moved asset behaves like a normal missing file.
 */
final class VideoMedia {
    static final MediaType VIDEO = MediaType.parseMediaType("video/mp4");
    private static final String DISPOSITION = "inline; filename=\"ai-simulation.mp4\"";

    private VideoMedia() {}

    static ResponseEntity<Resource> response(Path path) {
        return response(path, null);
    }

    static ResponseEntity<Resource> response(Path path, String rangeHeader) {
        long length = size(path);
        long[] range = rangeHeader == null || rangeHeader.isBlank() ? null : parse(rangeHeader, length);
        if (rangeHeader != null && !rangeHeader.isBlank() && range == null) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .contentType(VIDEO)
                    .header("Content-Range", "bytes */" + length)
                    .header("Accept-Ranges", "bytes")
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .build();
        }
        ResponseEntity.BodyBuilder builder = range == null
                ? ResponseEntity.ok()
                : ResponseEntity.status(HttpStatus.PARTIAL_CONTENT).contentLength(range[1] - range[0] + 1)
                        .header("Content-Range", "bytes " + range[0] + "-" + range[1] + "/" + length);
        builder.contentType(VIDEO)
                .header("Accept-Ranges", "bytes")
                .cacheControl(CacheControl.noStore())
                .header("Content-Disposition", DISPOSITION)
                .header("X-Content-Type-Options", "nosniff");
        if (range == null) builder.contentLength(length);
        Resource body = range == null ? new FileSystemResource(path) : slice(path, range[0], range[1]);
        return builder.body(body);
    }

    private static Resource slice(Path path, long start, long end) {
        try {
            byte[] all = Files.readAllBytes(path);
            return new ByteArrayResource(Arrays.copyOfRange(all, (int) start, (int) end + 1));
        } catch (IOException failure) {
            throw new IllegalStateException("media file disappeared", failure);
        }
    }

    /** Returns {@code [start, end]} or {@code null} when the range is malformed or unsatisfiable. */
    private static long[] parse(String header, long length) {
        String value = header.trim();
        if (!value.toLowerCase(java.util.Locale.ROOT).startsWith("bytes=")) return null;
        String spec = value.substring("bytes=".length()).trim();
        if (spec.contains(",")) return null;
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        try {
            String first = spec.substring(0, dash).trim();
            String second = spec.substring(dash + 1).trim();
            if (first.isEmpty()) {
                long suffix = Long.parseLong(second);
                if (suffix <= 0 || length == 0) return null;
                return new long[] {Math.max(0, length - suffix), length - 1};
            }
            long start = Long.parseLong(first);
            if (start < 0 || start >= length) return null;
            long end = second.isEmpty() ? length - 1 : Long.parseLong(second);
            if (end < start) return null;
            return new long[] {start, Math.min(end, length - 1)};
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    static long size(Path path) {
        try {
            return Files.size(path);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("media file disappeared", failure);
        }
    }

    static Path workDir(VideoProperties properties) {
        return Path.of(properties.getWorkDir()).toAbsolutePath().normalize();
    }
}
