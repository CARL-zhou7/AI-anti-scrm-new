package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.media.Mp3Frames;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Validates the first-iteration audio contract: 10 MiB is checked by the service, duration where inspectable. */
final class AudioDuration {
    private static final long MAX_MILLIS = 300_000;

    private AudioDuration() {}

    static String mime(String raw) {
        if (raw == null) throw unsupported();
        String value = raw.split(";")[0].strip().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "audio/mpeg", "audio/mp3" -> "audio/mpeg";
            case "audio/mp4", "audio/m4a", "audio/x-m4a" -> "audio/mp4";
            case "audio/wav", "audio/x-wav", "audio/wave" -> "audio/wav";
            case "audio/webm" -> "audio/webm";
            default -> throw unsupported();
        };
    }

    static String extension(String mime) {
        return switch (mime) {
            case "audio/mpeg" -> "mp3";
            case "audio/mp4" -> "m4a";
            case "audio/wav" -> "wav";
            default -> "webm";
        };
    }

    static void checkDuration(String mime, byte[] bytes) {
        long millis = switch (mime) {
            case "audio/wav" -> wav(bytes);
            case "audio/mpeg" -> mp3(bytes);
            // MP4/WebM containers need a demuxer that this iteration does not ship; size is still capped.
            default -> -1;
        };
        if (millis > MAX_MILLIS) throw new ApiException(422, "VALIDATION_FAILED", "音频不能超过 5 分钟");
    }

    private static long wav(byte[] bytes) {
        if (bytes.length < 44 || !tag(bytes, 0, "RIFF") || !tag(bytes, 8, "WAVE")) throw invalid();
        int at = 12;
        int byteRate = 0;
        long data = -1;
        while (at + 8 <= bytes.length) {
            String id = new String(bytes, at, 4, StandardCharsets.US_ASCII);
            long size = le32(bytes, at + 4);
            if (size < 0 || at + 8L + size > bytes.length) throw invalid();
            if ("fmt ".equals(id) && size >= 12) {
                byteRate = (int) le32(bytes, at + 16);
            } else if ("data".equals(id)) {
                data = size;
                break;
            }
            at += 8 + (int) size + ((size & 1) == 1 ? 1 : 0);
        }
        if (byteRate <= 0 || data < 0) throw invalid();
        return data * 1000 / byteRate;
    }

    private static long mp3(byte[] bytes) {
        try {
            return Mp3Frames.durationMillis(bytes);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
    }

    private static boolean tag(byte[] bytes, int at, String value) {
        return at + value.length() <= bytes.length
                && new String(bytes, at, value.length(), StandardCharsets.US_ASCII).equals(value);
    }

    private static long le32(byte[] bytes, int at) {
        if (at + 4 > bytes.length) throw invalid();
        return (bytes[at] & 0xffL) | (bytes[at + 1] & 0xffL) << 8 | (bytes[at + 2] & 0xffL) << 16
                | (bytes[at + 3] & 0xffL) << 24;
    }

    private static ApiException invalid() {
        return new ApiException(422, "VALIDATION_FAILED", "音频内容无法识别或已损坏");
    }

    private static ApiException unsupported() {
        return new ApiException(415, "UNSUPPORTED_MEDIA_TYPE", "仅支持 audio/mpeg、audio/mp4、audio/wav、audio/webm");
    }
}
