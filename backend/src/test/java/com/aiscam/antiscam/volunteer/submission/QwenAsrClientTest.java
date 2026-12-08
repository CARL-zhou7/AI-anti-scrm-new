package com.aiscam.antiscam.volunteer.submission;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenAsrClientTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void sendsPrivateBase64AudioAndReadsOutputText(@TempDir Path dir) throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<JsonNode> request = new AtomicReference<>();
        HttpServer server = server(exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            request.set(MAPPER.readTree(exchange.getRequestBody()));
            respond(exchange, 200, "{\"output\":{\"text\":\"合成测试转写文本\"},\"usage\":{\"duration\":3}}");
        });
        try {
            byte[] audio = "synthetic-wav".getBytes(StandardCharsets.UTF_8);
            Path file = dir.resolve("sample.wav");
            Files.write(file, audio);
            var client = client(server, Duration.ofSeconds(5), "test-key");

            assertEquals("合成测试转写文本", client.transcribe(file, "audio/wav"));

            assertEquals("Bearer test-key", authorization.get());
            assertEquals("qwen-audio-3.1-asr-flash", request.get().path("model").asText());
            assertEquals("wav", request.get().path("parameters").path("format").asText());
            String data = request.get().path("input").path("messages").get(0).path("content").get(0)
                    .path("input_audio").path("data").asText();
            assertTrue(data.startsWith("data:audio/wav;base64,"));
            assertArrayEquals(audio, Base64.getDecoder().decode(data.substring(data.indexOf(',') + 1)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsUnauthorizedWithoutEchoingTheKey() throws Exception {
        HttpServer server = server(exchange -> respond(exchange, 401,
                "{\"code\":\"InvalidApiKey\",\"request_id\":\"req-1\"}"));
        try {
            Path file = Files.writeString(Files.createTempFile("asr", ".wav"), "x");
            var client = client(server, Duration.ofSeconds(5), "secret-key");
            var failure = assertThrows(TranscriptionUnavailableException.class,
                    () -> client.transcribe(file, "audio/wav"));
            assertEquals("ASR_UNAUTHORIZED", failure.code());
            assertFalse(failure.getMessage().contains("secret-key"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsEmptyTextAsNonRetryable() throws Exception {
        HttpServer server = server(exchange -> respond(exchange, 200, "{\"output\":{}}"));
        try {
            Path file = Files.writeString(Files.createTempFile("asr", ".wav"), "x");
            var failure = assertThrows(AsrException.class,
                    () -> client(server, Duration.ofSeconds(5), "key").transcribe(file, "audio/wav"));
            assertEquals("ASR_EMPTY", failure.code());
            assertFalse(failure.retryable());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsMalformedResponseAsNonRetryable() throws Exception {
        HttpServer server = server(exchange -> respond(exchange, 200, "not-json"));
        try {
            Path file = Files.writeString(Files.createTempFile("asr", ".wav"), "x");
            var failure = assertThrows(AsrException.class,
                    () -> client(server, Duration.ofSeconds(5), "key").transcribe(file, "audio/wav"));
            assertEquals("ASR_RESPONSE_INVALID", failure.code());
            assertFalse(failure.retryable());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void timesOutAsRetryable() throws Exception {
        HttpServer server = server(exchange -> {
            try {
                Thread.sleep(1200);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "{\"output\":{\"text\":\"late\"}}");
        });
        try {
            Path file = Files.writeString(Files.createTempFile("asr", ".wav"), "x");
            var failure = assertThrows(AsrException.class,
                    () -> client(server, Duration.ofMillis(150), "key").transcribe(file, "audio/wav"));
            assertEquals("ASR_TIMEOUT", failure.code());
            assertTrue(failure.retryable());
        } finally {
            server.stop(0);
        }
    }

    private static QwenAsrClient client(HttpServer server, Duration timeout, String key) {
        return new QwenAsrClient("http://127.0.0.1:" + server.getAddress().getPort(),
                "qwen-audio-3.1-asr-flash", key, MAPPER, timeout);
    }

    private static HttpServer server(Handler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/services/aigc/multimodal-generation/generation", exchange -> {
            try {
                handler.handle(exchange);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return server;
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @FunctionalInterface
    private interface Handler {
        void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException;
    }
}
