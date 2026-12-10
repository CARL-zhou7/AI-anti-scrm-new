package com.aiscam.antiscam.video.render;

import com.aiscam.antiscam.config.VideoProperties;
import com.aiscam.antiscam.media.Mp3Frames;
import com.aiscam.antiscam.video.VideoException;
import com.aiscam.antiscam.video.snapshot.FinalCutAudio;
import com.aiscam.antiscam.video.snapshot.FinalCutDraft;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot.FinalCutLine;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Renders a real H.264/AAC MP4 from the immutable snapshot: one still per final line, one real MP3 per line,
 * a matching SRT timeline. FFmpeg is only invoked as an external tool; the JVM never fakes media.
 */
@Component
public class VideoRenderer {
    private static final Logger log = LoggerFactory.getLogger(VideoRenderer.class);
    static final long GAP_MS = 350;
    static final long TAIL_MS = 1_200;
    private static final int MAX_FFMPEG_LOG = 2_000;

    private final VideoProperties properties;

    public VideoRenderer(VideoProperties properties) {
        this.properties = properties;
    }

    public RenderedVideo render(FinalCutDraft draft, Path workDirectory) {
        return render(draft, workDirectory, () -> true);
    }

    /**
     * Renders while the caller keeps its job lease. The guard is checked before every FFmpeg attempt and once per
     * 200 ms while the encoder blocks; a lost lease forcibly stops the encoder and throws {@code LEASE_LOST}, so an old
     * worker never keeps writing after a newer generation took over.
     */
    public RenderedVideo render(FinalCutDraft draft, Path workDirectory, BooleanSupplier stillLeased) {
        try {
            Files.createDirectories(workDirectory);
            var timeline = VideoTimeline.of(draft, GAP_MS, TAIL_MS);
            Path slides = workDirectory.resolve("slides");
            Files.createDirectories(slides);

            Map<String, byte[]> avatars = draft.avatars() == null ? Map.of() : draft.avatars();
            Map<String, FinalCutLine> roundMessages = new LinkedHashMap<>();
            int previousRound = 0;
            List<Path> slideFiles = new ArrayList<>();
            byte[] cover = null;
            boolean partial = "PARTIAL".equals(draft.snapshot().kind());
            for (int i = 0; i < timeline.cues().size(); i++) {
                var line = timeline.cues().get(i).line();
                if (line.roundNo() == 0 || line.roundNo() != previousRound) roundMessages.clear();
                roundMessages.put(line.speaker(), line);
                previousRound = line.roundNo();
                byte[] frame = SlideRenderer.png(line, roundMessages, avatars, draft.snapshot().title(), partial,
                        properties.getWidth(), properties.getHeight());
                if (cover == null) {
                    cover = frame;
                }
                Path file = slides.resolve(String.format("slide-%04d.png", i));
                Files.write(file, frame);
                slideFiles.add(file);
            }
            Path coverFile = workDirectory.resolve("cover.png");
            Files.write(coverFile, cover);

            Path concatFile = workDirectory.resolve("slides.txt");
            Files.writeString(concatFile, concatList(timeline, slideFiles), StandardCharsets.UTF_8);

            Path audioFile = workDirectory.resolve("audio.mp3");
            Files.write(audioFile, mergeAudio(draft));

            Path srtFile = workDirectory.resolve("final.srt");
            Files.writeString(srtFile, SubtitleWriter.srt(timeline), StandardCharsets.UTF_8);

            Path ffmpeg = FfmpegLocator.locate(properties);
            if (ffmpeg == null) throw new VideoException("FFMPEG_UNAVAILABLE");
            Path output = workDirectory.resolve("final.mp4");
            String totalSeconds = String.format(java.util.Locale.ROOT, "%.3f", timeline.totalMs() / 1000.0);
            String lastError = null;
            for (String codec : FfmpegLocator.codecs(properties)) {
                if (!stillLeased.getAsBoolean()) throw new VideoException("LEASE_LOST");
                Files.deleteIfExists(output);
                List<String> command = ffmpegCommand(ffmpeg, concatFile, audioFile, output, codec, totalSeconds);
                FfmpegResult result = run(command, workDirectory.resolve("ffmpeg.log"), stillLeased);
                if (result.exitCode() == 0 && Files.isRegularFile(output) && Files.size(output) > 1024) {
                    log.info("rendered final cut: codec={} size={}x{} durationMs={} bytes={}", codec,
                            properties.getWidth(), properties.getHeight(), timeline.totalMs(), Files.size(output));
                    return new RenderedVideo(output, srtFile, coverFile, timeline.totalMs());
                }
                lastError = codec + ":" + result.log();
                log.warn("ffmpeg codec {} failed to encode the final cut: {}", codec, result.log());
            }
            // Keep the persisted failure code short: the database column is VARCHAR(64) and a raw ffmpeg
            // stderr dump must never overflow it. The full log stays in the application log only.
            log.warn("ffmpeg failed to encode the final cut, lastAttempt={}", lastError);
            throw new VideoException("FFMPEG_FAILED");
        } catch (IOException ex) {
            throw new VideoException("RENDER_IO_FAILED", ex);
        }
    }

    private List<String> ffmpegCommand(Path ffmpeg, Path concatFile, Path audioFile, Path output, String codec,
            String totalSeconds) {
        List<String> command = new ArrayList<>();
        command.add(ffmpeg.toString());
        command.addAll(List.of("-y", "-hide_banner", "-loglevel", "error",
                "-f", "concat", "-safe", "0", "-i", concatFile.toString(),
                "-i", audioFile.toString(),
                "-map", "0:v:0", "-map", "1:a:0"));
        command.addAll(videoArgs(codec));
        command.addAll(List.of("-pix_fmt", "yuv420p", "-r", Integer.toString(properties.getFps()),
                "-c:a", "aac", "-b:a", "96k", "-ar", "44100", "-ac", "2",
                "-movflags", "+faststart", "-t", totalSeconds, output.toString()));
        return command;
    }

    /**
     * Encoder-specific quality arguments. libx264 is the reference quality path (CRF 16, high profile); every
     * fallback encoder has its own rate-control surface so a build without libx264 still produces a sane 1080p file.
     * The slides are rendered at the configured frame size directly, so no ffmpeg scale/upscale filter is involved.
     */
    private List<String> videoArgs(String codec) {
        return switch (codec) {
            case "libx264" -> List.of("-c:v", "libx264", "-preset", "medium", "-crf", "16", "-profile:v", "high");
            case "libo264rt" -> List.of("-c:v", "libo264rt", "-b:v", "8M", "-maxrate", "12M", "-bufsize", "16M");
            case "h264_nvenc" -> List.of("-c:v", "h264_nvenc", "-preset", "p5", "-rc", "vbr", "-cq", "19", "-b:v", "0");
            case "h264_mf" -> List.of("-c:v", "h264_mf", "-rate_control", "quality", "-quality", "80");
            case "h264_amf" -> List.of("-c:v", "h264_amf", "-rc", "cqp", "-qp_i", "20", "-qp_p", "20");
            case "libopenh264" -> List.of("-c:v", "libopenh264", "-b:v", "8M");
            default -> List.of("-c:v", codec);
        };
    }

    private String concatList(VideoTimeline timeline, List<Path> slides) {
        StringBuilder concat = new StringBuilder();
        var cues = timeline.cues();
        for (int i = 0; i < cues.size(); i++) {
            long slotEnd = i + 1 < cues.size() ? cues.get(i + 1).startMs() : timeline.totalMs();
            double seconds = (slotEnd - cues.get(i).startMs()) / 1000.0;
            concat.append("file '").append(concatPath(slides.get(i))).append("'\n")
                    .append("duration ").append(String.format(java.util.Locale.ROOT, "%.3f", seconds)).append('\n');
        }
        // The concat demuxer ignores the last entry's duration, so repeat the last slide once.
        concat.append("file '").append(concatPath(slides.get(slides.size() - 1))).append("'\n");
        return concat.toString();
    }

    private String concatPath(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/').replace("'", "'\\''");
    }

    private byte[] mergeAudio(FinalCutDraft draft) {
        Map<String, FinalCutAudio> byLine = new LinkedHashMap<>();
        for (FinalCutAudio audio : draft.audio()) byLine.put(audio.lineId(), audio);
        ByteArrayOutputStream merged = new ByteArrayOutputStream();
        Mp3Frames.AudioFormat format = null;
        for (var line : draft.snapshot().lines()) {
            FinalCutAudio audio = byLine.get(line.lineId());
            if (audio == null || audio.mp3() == null) throw new VideoException("AUDIO_MISSING");
            Mp3Frames.AudioFormat current = Mp3Frames.format(audio.mp3());
            if (format == null) {
                format = current;
            } else if (format.sampleRate() != current.sampleRate() || format.channels() != current.channels()) {
                throw new VideoException("AUDIO_FORMAT_MISMATCH");
            }
            byte[] frames = Mp3Frames.frames(audio.mp3());
            merged.writeBytes(frames);
        }
        if (merged.size() == 0) throw new VideoException("AUDIO_MISSING");
        return merged.toByteArray();
    }

    private FfmpegResult run(List<String> command, Path logFile, BooleanSupplier stillLeased) {
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            builder.redirectOutput(logFile.toFile());
            Process process = builder.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(properties.getFfmpegTimeoutSeconds());
            while (true) {
                if (process.waitFor(200, TimeUnit.MILLISECONDS)) break;
                if (!stillLeased.getAsBoolean()) {
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                    throw new VideoException("LEASE_LOST");
                }
                if (System.nanoTime() > deadline) {
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                    throw new VideoException("FFMPEG_TIMEOUT");
                }
            }
            String log = Files.isRegularFile(logFile)
                    ? new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8) : "";
            if (log.length() > MAX_FFMPEG_LOG) log = log.substring(0, MAX_FFMPEG_LOG);
            return new FfmpegResult(process.exitValue(), log.strip());
        } catch (IOException ex) {
            throw new VideoException("FFMPEG_START_FAILED", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new VideoException("RENDER_INTERRUPTED", ex);
        }
    }

    private record FfmpegResult(int exitCode, String log) {}
}
