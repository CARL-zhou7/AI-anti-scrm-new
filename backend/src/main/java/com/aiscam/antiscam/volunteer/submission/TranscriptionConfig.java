package com.aiscam.antiscam.volunteer.submission;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class TranscriptionConfig {
    /**
     * Uses the Bailian Qwen-Audio ASR endpoint when base URL and key are present. Without them the job fails
     * with ASR_NOT_CONFIGURED; it never fabricates a transcript and never prevents application startup.
     */
    @Bean
    @ConditionalOnMissingBean(TranscriptionClient.class)
    TranscriptionClient transcriptionClient(
            @Value("${app.v4.transcription.qwen-base-url:}") String baseUrl,
            @Value("${app.v4.transcription.qwen-api-key:}") String apiKey,
            @Value("${app.v4.transcription.qwen-model:qwen-audio-3.1-asr-flash}") String model,
            @Value("${app.v4.transcription.qwen-timeout-seconds:60}") long timeoutSeconds,
            ObjectMapper mapper) {
        if (baseUrl.isBlank() || apiKey.isBlank()) {
            return (audio, mimeType) -> {
                throw new TranscriptionUnavailableException("ASR_NOT_CONFIGURED",
                        "ASR base URL or API key is not configured");
            };
        }
        return new QwenAsrClient(baseUrl, model, apiKey, mapper,
                Duration.ofSeconds(Math.max(5, Math.min(timeoutSeconds, 180))));
    }
}
