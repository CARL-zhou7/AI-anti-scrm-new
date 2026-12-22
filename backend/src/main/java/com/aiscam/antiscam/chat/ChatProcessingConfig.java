package com.aiscam.antiscam.chat;

import com.aiscam.antiscam.volunteer.submission.QwenAsrClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ChatProcessingConfig {
    private final Provider model;
    private final QwenAsrClient asr;
    private final String asrName;
    private final String policyVersion;
    private final boolean rtc;

    ChatProcessingConfig(ObjectMapper mapper,
            @Value("${app.chat.analysis-url:}") String analysisUrl,
            @Value("${app.chat.analysis-key:}") String analysisKey,
            @Value("${app.chat.analysis-model:}") String analysisModel,
            @Value("${app.chat.analysis-provider:}") String analysisProvider,
            @Value("${app.chat.asr-url:${APP_CHAT_ASR_URL:}}") String asrUrl,
            @Value("${app.chat.asr-key:${APP_CHAT_ASR_KEY:}}") String asrKey,
            @Value("${app.chat.asr-model:${APP_CHAT_ASR_MODEL:}}") String asrModel,
            @Value("${app.chat.asr-provider:${APP_CHAT_ASR_PROVIDER:}}") String asrProvider,
            @Value("${app.chat.processing-policy-version:${APP_CHAT_PROCESSING_POLICY_VERSION:}}") String processingPolicyVersion,
            @Value("${app.chat.rtc-enabled:false}") boolean rtc) {
        boolean analysis = !analysisUrl.isBlank();
        boolean transcription = !asrUrl.isBlank();
        boolean versioned = analysis || transcription && !processingPolicyVersion.isBlank();
        if (versioned && !processingPolicyVersion.matches("[A-Za-z0-9._-]{1,32}")) {
            throw new IllegalArgumentException("Chat processing requires a distinct reviewed policy version");
        }
        this.policyVersion = versioned ? "cloud-" + processingPolicyVersion : "chat-web-1";
        this.rtc = rtc;
        this.model = analysis ? provider(analysisUrl, analysisKey, analysisModel, analysisProvider) : null;
        if (transcription) {
            var provider = provider(asrUrl, asrKey, asrModel, asrProvider);
            this.asr = new QwenAsrClient(provider.baseUrl(), provider.model(), provider.key(), mapper, Duration.ofSeconds(40));
            this.asrName = provider.name();
        } else {
            this.asr = null;
            this.asrName = "";
        }
    }

    private static Provider provider(String base, String key, String model, String name) {
        var uri = URI.create(base);
        var host = uri.getHost();
        boolean local = "localhost".equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
        if (host == null || uri.getRawUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || local && "http".equals(uri.getScheme()))
                || key.isBlank() || model.isBlank() || name.isBlank()) {
            throw new IllegalArgumentException("Chat processor requires a valid URL, API key, model and provider disclosure");
        }
        return new Provider(base.replaceAll("/+$", ""), key, model, name);
    }

    Provider model() { return model; }
    QwenAsrClient asr() { return asr; }
    String policyVersion() { return policyVersion; }
    Capabilities capabilities() {
        return new Capabilities(model != null, asr != null, model == null ? "" : model.name(), asrName, rtc);
    }

    record Capabilities(boolean analysis, boolean transcription, String analysisProvider, String transcriptionProvider,
                        boolean rtcEnabled) {}
    record Provider(String baseUrl, String key, String model, String name) {}
}
