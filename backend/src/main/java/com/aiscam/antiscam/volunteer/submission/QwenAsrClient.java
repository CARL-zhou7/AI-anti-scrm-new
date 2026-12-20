package com.aiscam.antiscam.volunteer.submission;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Alibaba Cloud Model Studio (Bailian) Qwen-Audio-ASR synchronous adapter.
 * Audio is sent as a Base64 data URI; no public URL or shared bucket is required.
 */
public final class QwenAsrClient implements TranscriptionClient {
    private static final URI PATH = URI.create("/api/v1/services/aigc/multimodal-generation/generation");
    private static final long MAX_RESPONSE_BYTES = 2L * 1024 * 1024;
    private static final Set<String> FORMATS = Set.of("wav", "mp3", "m4a", "mp4", "webm");

    private final URI endpoint;
    private final String model;
    private final String apiKey;
    private final ObjectMapper mapper;
    private final Duration timeout;
    private final HttpClient http;

    public QwenAsrClient(String baseUrl, String model, String apiKey, ObjectMapper mapper, Duration timeout) {
        if (baseUrl == null || baseUrl.isBlank()) throw new IllegalArgumentException("ASR base URL is required");
        if (apiKey == null || apiKey.isBlank()) throw new IllegalArgumentException("ASR API key is required");
        if (model == null || model.isBlank()) throw new IllegalArgumentException("ASR model is required");
        this.endpoint = endpoint(baseUrl);
        this.model = model;
        this.apiKey = apiKey;
        this.mapper = mapper;
        this.timeout = timeout.isNegative() || timeout.isZero() ? Duration.ofSeconds(60) : timeout;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public String transcribe(Path audio, String mimeType) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(audio);
        } catch (IOException ex) {
            throw new AsrException("ASR_AUDIO_UNREADABLE", "Audio file could not be read", true);
        }
        return transcribe(bytes, mimeType);
    }

    public String transcribe(byte[] bytes, String mimeType) {
        String format = format(mimeType);
        String data = "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        var message = body.putObject("input").putArray("messages").addObject();
        message.put("role", "user");
        var content = message.putArray("content").addObject();
        content.put("type", "input_audio");
        content.putObject("input_audio").put("data", data);
        body.putObject("parameters").put("format", format);

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(endpoint)
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .header("X-DashScope-SSE", "disable")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)))
                    .build();
        } catch (IOException ex) {
            throw new AsrException("ASR_REQUEST_INVALID", "ASR request could not be encoded", false);
        }
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (HttpTimeoutException ex) {
            throw new AsrException("ASR_TIMEOUT", "ASR request timed out", true);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AsrException("ASR_INTERRUPTED", "ASR request was interrupted", true);
        } catch (IOException ex) {
            throw new AsrException("ASR_NETWORK", "ASR request failed", true);
        }
        int status = response.statusCode();
        if (status == 401 || status == 403) {
            throw new TranscriptionUnavailableException("ASR_UNAUTHORIZED",
                    "ASR provider rejected the credentials (HTTP " + status + ")");
        }
        if (status != 200) {
            throw new AsrException("ASR_HTTP_" + status,
                    "ASR provider returned HTTP " + status + details(response.body()), status == 429 || status >= 500);
        }
        if (response.body().length == 0 || response.body().length > MAX_RESPONSE_BYTES) {
            throw new AsrException("ASR_RESPONSE_INVALID", "ASR response size is invalid", false);
        }
        JsonNode json;
        try {
            json = mapper.readTree(response.body());
        } catch (IOException ex) {
            throw new AsrException("ASR_RESPONSE_INVALID", "ASR response was not JSON", false);
        }
        String text = json.path("output").path("text").asText("").strip();
        if (text.isEmpty()) {
            throw new AsrException("ASR_EMPTY", "ASR returned no text", false);
        }
        return text;
    }

    private static URI endpoint(String baseUrl) {
        String base = baseUrl.strip().replaceAll("/+$", "");
        URI uri;
        try {
            uri = URI.create(base);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("ASR base URL is invalid");
        }
        if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())
                || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("ASR base URL is invalid");
        }
        return URI.create(base + PATH);
    }

    private static String format(String mimeType) {
        String format = switch (mimeType == null ? "" : mimeType.toLowerCase(Locale.ROOT)) {
            case "audio/wav", "audio/x-wav", "audio/wave" -> "wav";
            case "audio/mpeg", "audio/mp3" -> "mp3";
            case "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a";
            case "audio/webm" -> "webm";
            default -> "";
        };
        if (!FORMATS.contains(format)) throw new AsrException("ASR_FORMAT_UNSUPPORTED", "Unsupported ASR audio format", false);
        return format;
    }

    private String details(byte[] body) {
        try {
            JsonNode error = mapper.readTree(body);
            String code = safe(error.path("code").asText(""));
            String requestId = safe(error.path("request_id").asText(""));
            StringBuilder text = new StringBuilder();
            if (!code.isEmpty()) text.append(" code=").append(code);
            if (!requestId.isEmpty()) text.append(" request_id=").append(requestId);
            return text.toString();
        } catch (IOException ignored) {
            return "";
        }
    }

    private static String safe(String value) {
        return value != null && value.matches("[A-Za-z0-9_.-]{1,128}") ? value : "";
    }
}
