package com.aiscam.antiscam.video.render;

import com.aiscam.antiscam.config.VideoProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Finds a real ffmpeg binary: configured path first, then PATH. Nothing is ever installed automatically. */
public final class FfmpegLocator {
    private FfmpegLocator() {}

    static Path locate(VideoProperties properties) {
        return locate(properties.getFfmpegPath());
    }

    public static Path locate(String configured) {
        if (configured != null && !configured.isBlank()) {
            Path path = Path.of(configured);
            if (Files.isDirectory(path)) {
                Path candidate = path.resolve(executableName());
                if (Files.isExecutable(candidate)) return candidate;
            } else if (Files.isExecutable(path)) {
                return path;
            }
        }
        String pathVariable = System.getenv("PATH");
        if (pathVariable == null) return null;
        for (String entry : pathVariable.split(java.io.File.pathSeparator)) {
            if (entry.isBlank()) continue;
            Path candidate = Path.of(entry).resolve(executableName());
            if (Files.isExecutable(candidate)) return candidate;
        }
        return null;
    }

    static String executableName() {
        return System.getProperty("os.name", "").toLowerCase().contains("win") ? "ffmpeg.exe" : "ffmpeg";
    }

    /**
     * Encoder preference. libx264 is the quality reference (CRF, software, deterministic); the remaining encoders are
     * platform fallbacks for builds without libx264 and get their own rate-control arguments in {@link VideoRenderer}.
     * {@code VIDEO_CODEC} forces a single encoder first, which the smoke/test runs use to exercise both paths.
     */
    static List<String> codecs(VideoProperties properties) {
        List<String> codecs = new ArrayList<>();
        if (System.getenv("VIDEO_CODEC") != null && !System.getenv("VIDEO_CODEC").isBlank()) {
            codecs.add(System.getenv("VIDEO_CODEC").strip());
        }
        codecs.addAll(List.of("libx264", "libo264rt", "h264_nvenc", "h264_mf", "h264_amf", "libopenh264"));
        return codecs.stream().distinct().toList();
    }
}
