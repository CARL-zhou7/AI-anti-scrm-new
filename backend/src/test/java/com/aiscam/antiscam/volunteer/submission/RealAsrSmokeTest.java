package com.aiscam.antiscam.volunteer.submission;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Manual real-provider smoke test; never runs in the normal suite.
 * Uses Alibaba's public synthetic Chinese WAV sample (no personal data).
 * Run with ASR_REAL_TEST=1 and the same QWEN_* variables as the backend.
 */
@EnabledIfEnvironmentVariable(named = "ASR_REAL_TEST", matches = "1")
class RealAsrSmokeTest {
    private static final String SAMPLE =
            "https://g-adoc.alcasset.com/media/maas_docs/sfm-cn/zh/audios/6a4b3c2d1e0f9093.wav";

    @Test
    void transcribesPublicSyntheticSample() throws Exception {
        String base = env("QWEN_ASR_BASE_URL", "QWEN_TTS_BASE_URL");
        String key = env("QWEN_ASR_API_KEY", "QWEN_API_KEY");
        String model = System.getenv().getOrDefault("QWEN_ASR_MODEL", "qwen-audio-3.1-asr-flash");
        if (base.isBlank() || key.isBlank()) {
            throw new IllegalStateException("QWEN_ASR_BASE_URL/QWEN_TTS_BASE_URL and QWEN_API_KEY are required");
        }
        Path audio = Files.createTempFile("asr-sample", ".wav");
        try {
            var response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(SAMPLE)).timeout(Duration.ofSeconds(30)).GET().build(),
                    HttpResponse.BodyHandlers.ofFile(audio));
            if (response.statusCode() != 200) throw new IllegalStateException("sample download HTTP " + response.statusCode());
            var client = new QwenAsrClient(base, model, key, new ObjectMapper(), Duration.ofSeconds(90));
            String text = client.transcribe(audio, "audio/wav");
            assertFalse(text.isBlank());
            System.out.println("[real-asr] characters=" + text.codePointCount(0, text.length())
                    + " prefix=" + text.substring(0, Math.min(12, text.length())));
        } finally {
            Files.deleteIfExists(audio);
        }
    }

    private static String env(String primary, String fallback) {
        String value = System.getenv(primary);
        return value == null || value.isBlank() ? System.getenv().getOrDefault(fallback, "") : value;
    }
}
