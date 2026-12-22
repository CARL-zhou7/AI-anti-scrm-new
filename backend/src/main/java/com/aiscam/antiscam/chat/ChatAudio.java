package com.aiscam.antiscam.chat;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.video.render.FfmpegLocator;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class ChatAudio {
    private static final Logger log = LoggerFactory.getLogger(ChatAudio.class);
    private static final int MAX_UPLOAD = 5 * 1024 * 1024;
    private static final int SAMPLE_RATE = 16000;
    private static final int MAX_PCM = 60 * SAMPLE_RATE * 2;
    private final Semaphore decoders = new Semaphore(2);
    private final String executable;

    ChatAudio(@Value("${app.chat.ffmpeg:${APP_CHAT_FFMPEG:${app.video.ffmpeg-path:}}}") String executable) {
        this.executable = executable;
    }

    public Decoded decode(MultipartFile audio) {
        if (audio.getSize() > MAX_UPLOAD) throw invalid(413, "FILE_TOO_LARGE", "语音文件不能超过 5 MiB");
        if (!decoders.tryAcquire()) throw invalid(503, "SERVICE_UNAVAILABLE", "语音处理繁忙，请稍后重试");
        try {
            byte[] payload = audio.getBytes();
            String format = format(payload);
            byte[] pcm = decode(payload, format);
            if (pcm.length > MAX_PCM) throw invalid(400, "INVALID_AUDIO", "语音不能超过 60 秒");
            if (pcm.length == 0 || pcm.length % 2 != 0) throw badAudio();
            int duration = (pcm.length * 1000 + SAMPLE_RATE * 2 - 1) / (SAMPLE_RATE * 2);
            return new Decoded(wav(pcm), duration, digest(payload));
        } catch (IOException error) {
            throw badAudio();
        } finally {
            decoders.release();
        }
    }

    byte[] recording(byte[] payload, int skipMs, int durationMs) {
        if (payload.length > MAX_UPLOAD || !decoders.tryAcquire()) {
            throw invalid(503, "SERVICE_UNAVAILABLE", "录音整理繁忙，请稍后重试");
        }
        try {
            String container = payload.length >= 12 && payload[0] == 'R' && payload[1] == 'I'
                    && payload[2] == 'F' && payload[3] == 'F' ? "wav" : format(payload);
            byte[] pcm = decode(payload, container);
            int start = Math.min(pcm.length, skipMs * 32);
            int end = Math.min(pcm.length, start + durationMs * 32);
            if (end <= start) throw badAudio();
            return wav(java.util.Arrays.copyOfRange(pcm, start, end));
        } finally { decoders.release(); }
    }

    private byte[] decode(byte[] upload, String format) {
        var binary = FfmpegLocator.locate(executable);
        if (binary == null) {
            log.warn("FFmpeg for chat audio was not found. Check APP_CHAT_FFMPEG, VIDEO_FFMPEG or PATH.");
            throw invalid(503, "SERVICE_UNAVAILABLE", "语音解码暂不可用");
        }
        Process process;
        try {
            process = new ProcessBuilder(binary.toAbsolutePath().toString(), "-nostdin", "-v", "error", "-xerror",
                    "-protocol_whitelist", "pipe", "-max_alloc", "16777216", "-threads", "1",
                    "-err_detect", "explode", "-f", format, "-i", "pipe:0", "-map", "0:a:0",
                    "-vn", "-sn", "-dn", "-t", "61", "-ac", "1", "-ar", Integer.toString(SAMPLE_RATE),
                    "-f", "s16le", "pipe:1")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException error) {
            log.warn("Unable to start FFmpeg for chat audio: {}", error.getMessage());
            throw invalid(503, "SERVICE_UNAVAILABLE", "语音解码暂不可用");
        }
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var write = workers.submit(() -> {
                    try (var input = process.getOutputStream()) { input.write(upload); }
                    return null;
                });
                var read = workers.submit(() -> {
                    try (var output = process.getInputStream()) { return output.readNBytes(MAX_PCM + 64 * 1024); }
                });
                if (!process.waitFor(12, TimeUnit.SECONDS) || process.exitValue() != 0) throw badAudio();
                write.get();
                return read.get();
            } finally {
                process.destroyForcibly();
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw invalid(503, "SERVICE_UNAVAILABLE", "语音处理已中断，请稍后重试");
        } catch (ExecutionException error) {
            throw badAudio();
        }
    }

    private static String format(byte[] bytes) {
        if (bytes.length >= 12 && bytes[0] == 0x1a && bytes[1] == 0x45
                && bytes[2] == (byte) 0xdf && bytes[3] == (byte) 0xa3) return "matroska";
        if (bytes.length >= 12 && bytes[4] == 'f' && bytes[5] == 't' && bytes[6] == 'y' && bytes[7] == 'p') return "mov";
        if (bytes.length >= 12 && bytes[0] == 'O' && bytes[1] == 'g' && bytes[2] == 'g' && bytes[3] == 'S') return "ogg";
        throw badAudio();
    }

    private static byte[] wav(byte[] pcm) {
        return ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.length)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1)
                .putShort((short) 1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.length).put(pcm).array();
    }

    static byte[] mix(java.util.List<Clip> clips, int startMs, int durationMs) {
        int samples = durationMs * 16;
        int[] mixed = new int[samples];
        for (var clip : clips) {
            var pcm = ByteBuffer.wrap(clip.wav()).order(ByteOrder.LITTLE_ENDIAN);
            int offset = (clip.startMs() - startMs) * 16;
            for (int source = 0; source < (clip.wav().length - 44) / 2; source++) {
                int target = offset + source;
                if (target >= 0 && target < samples) mixed[target] += pcm.getShort(44 + source * 2);
            }
        }
        var output = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int sample : mixed) output.putShort((short) Math.clamp(sample, Short.MIN_VALUE, Short.MAX_VALUE));
        return wav(output.array());
    }

    record Clip(int startMs, byte[] wav) {}

    private static String digest(byte[] payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static ApiException badAudio() {
        return invalid(400, "INVALID_AUDIO", "请上传可解码的 WebM、MP4 或 Ogg 语音");
    }

    private static ApiException invalid(int status, String code, String message) {
        return new ApiException(status, code, message);
    }

    public record Decoded(byte[] wav, int durationMs, String inputDigest) {}
}
