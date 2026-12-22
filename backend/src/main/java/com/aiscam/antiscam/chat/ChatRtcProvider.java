package com.aiscam.antiscam.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ChatRtcProvider {
    private static final String API_HOST = "rtc.volcengineapi.com";
    private static final String VERSION = "2023-11-01";
    private static final String REGION = "cn-north-1";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final HexFormat HEX = HexFormat.of();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final boolean enabled;
    private final String appId;
    private final String appKey;
    private final String accessKey;
    private final String secretKey;
    private final String disclosureVersion;
    private final URI endpoint;
    private final ObjectMapper json;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    ChatRtcProvider(ObjectMapper json, Clock clock, @Value("${app.chat.rtc-enabled:false}") boolean enabled,
                    @Value("${app.chat.rtc-app-id:}") String appId,
                    @Value("${app.chat.rtc-app-key:}") String appKey,
                    @Value("${app.chat.rtc-access-key:}") String accessKey,
                    @Value("${app.chat.rtc-secret-key:}") String secretKey,
                    @Value("${app.chat.rtc-disclosure-version:}") String disclosureVersion,
                    @Value("${app.chat.rtc-api-url:https://rtc.volcengineapi.com}") String apiUrl) {
        this.enabled = enabled;
        this.appId = appId;
        this.appKey = appKey;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.disclosureVersion = disclosureVersion;
        this.endpoint = enabled ? endpoint(apiUrl) : URI.create("https://" + API_HOST);
        this.json = json;
        this.clock = clock;
        if (enabled && (!appId.matches("[A-Za-z0-9]{24}") || appKey.isBlank() || accessKey.isBlank() || secretKey.isBlank())) {
            throw new IllegalArgumentException("RTC pilot requires an App ID, App Key and OpenAPI credentials");
        }
        if (enabled && !disclosureVersion.matches("[A-Za-z0-9._-]{1,32}")) {
            throw new IllegalArgumentException("RTC pilot requires a reviewed media disclosure version");
        }
    }

    boolean enabled() { return enabled; }
    String appId() { return appId; }
    String disclosureVersion() { return disclosureVersion; }
    boolean matches(String candidate) { return enabled && appId.equals(candidate); }

    ChatCallModels.Credential credential(String room, String uid, String peer, Instant expires) {
        return new ChatCallModels.Credential(appId, room, uid, peer,
                token(appId, appKey, room, uid, clock.instant(), expires, RANDOM.nextInt()), expires);
    }

    Set<String> online(String room) {
        return online(room, false);
    }

    Set<String> online(String room, boolean recording) {
        var response = call("GET", "GetRoomOnlineUsers", Map.of("AppId", appId, "RoomId", room, "Property", "true"), Map.of());
        return onlineUsers(response, recording);
    }

    static Set<String> onlineUsers(JsonNode response, boolean recording) {
        var exists = response.path("RoomExists");
        if (!exists.isBoolean()) throw new Unavailable();
        if (!exists.booleanValue()) return Set.of();
        var users = new HashSet<String>();
        int total = 0;
        for (var field : new String[] { "VisibleUserList", "InvisibleUserList" }) {
            var list = response.path(field);
            if (!list.isArray() && !list.isNull() && !list.isMissingNode()) throw new Unavailable();
            for (var item : list) {
                total++;
                if (!item.isObject()) throw new Unavailable();
                // Live responses use UserID; the documented field name is UserId.
                var documented = item.path("UserId");
                var actual = item.path("UserID");
                if (!documented.isMissingNode() && !actual.isMissingNode() && !documented.equals(actual)) throw new Unavailable();
                var identity = actual.isMissingNode() ? documented : actual;
                if (!identity.isTextual() || identity.textValue().isBlank()) throw new Unavailable();
                // Only the vendor-identified audio slicing service is allowed alongside the two business accounts.
                if (recording && item.path("MediaProcessingType").asInt() == 29) continue;
                users.add(identity.textValue());
            }
        }
        if (response.path("TotalUser").isIntegralNumber() && response.path("TotalUser").intValue() > total) {
            // Incomplete membership cannot establish that the room contains only the expected users.
            throw new Unavailable();
        }
        return Set.copyOf(users);
    }

    void close(String room) {
        var result = call("POST", "BanRoomUser", Map.of(), Map.of("AppId", appId, "RoomId", room,
                "ForbiddenInterval", ChatCalls.TOKEN_SECONDS * 2));
        if (!"success".equals(result.path("Message").asText())) throw new Unavailable();
    }

    void startRecording(String room, String task, java.util.List<String> users, Map<String, Object> storage) {
        var streams = new java.util.ArrayList<Map<String, Object>>();
        for (int i = 0; i < users.size(); i++) {
            streams.add(Map.of("Index", i, "UserId", users.get(i), "StreamType", 0));
        }
        call("POST", "StartSegment", Map.of(), Map.of("AppId", appId, "RoomId", room, "TaskId", task,
                "Duration", 20, "MaxIdleTime", 30, "TargetStreams", Map.of("StreamList", streams),
                "StorageConfig", storage,
                "FileNameConfig", Map.of("Pattern", "{TaskId}_{UserId}_{StartTime}_{Duration}"),
                "Control", Map.of("Align", true, "Mixed", false, "IgnoreSilence", false, "RedundantDuration", 0)));
    }

    void stopRecording(String room, String task) {
        call("POST", "StopSegment", Map.of(), Map.of("AppId", appId, "RoomId", room, "TaskId", task));
    }

    JsonNode recordingTask(String room, String task) {
        return call("GET", "GetSegmentTask", Map.of("AppId", appId, "RoomId", room, "TaskId", task), Map.of())
                .path("SegmentTask");
    }

    private JsonNode call(String method, String action, Map<String, String> parameters, Map<String, Object> payload) {
        var query = new TreeMap<>(parameters);
        query.put("Action", action);
        query.put("Version", VERSION);
        var encoded = query.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
        try {
            String body = "POST".equals(method) ? json.writeValueAsString(payload) : "";
            String date = DATE.format(clock.instant());
            String host = endpoint.getRawAuthority();
            String hash = HEX.formatHex(ChatService.hash(body));
            var request = HttpRequest.newBuilder(URI.create(endpoint + "/?" + encoded)).timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json").header("X-Date", date).header("X-Content-Sha256", hash)
                    .header("Authorization", authorization(method, host, encoded, date, hash, accessKey, secretKey))
                    .method(method, "POST".equals(method) ? HttpRequest.BodyPublishers.ofString(body) : HttpRequest.BodyPublishers.noBody())
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body().length() > 128_000) throw new Unavailable();
            var value = json.readTree(response.body());
            var result = value.path("Result");
            boolean segmentOk = ("StartSegment".equals(action) || "StopSegment".equals(action)) && "ok".equals(result.asText());
            if ((!result.isObject() && !segmentOk) || value.path("ResponseMetadata").hasNonNull("Error")) throw new Unavailable();
            return result;
        } catch (IOException e) {
            throw new Unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable();
        }
    }

    static String authorization(String method, String host, String query, String date, String hash, String access, String secret) {
        String names = "content-type;host;x-content-sha256;x-date";
        String headers = "content-type:application/json\nhost:" + host + "\nx-content-sha256:" + hash + "\nx-date:" + date + "\n";
        String canonical = method + "\n/\n" + query + "\n" + headers + "\n" + names + "\n" + hash;
        String day = date.substring(0, 8);
        String scope = day + "/" + REGION + "/rtc/request";
        String input = "HMAC-SHA256\n" + date + "\n" + scope + "\n" + HEX.formatHex(ChatService.hash(canonical));
        byte[] dayKey = hmac(bytes(secret), bytes(day));
        byte[] regionKey = hmac(dayKey, bytes(REGION));
        byte[] signKey = hmac(hmac(regionKey, bytes("rtc")), bytes("request"));
        return "HMAC-SHA256 Credential=" + access + "/" + scope + ", SignedHeaders=" + names
                + ", Signature=" + HEX.formatHex(hmac(signKey, bytes(input)));
    }

    // Token 001 format from the published VolcEngineRTC AccessToken reference.
    static String token(String appId, String appKey, String room, String uid, Instant issued, Instant expires, int nonce) {
        var message = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(nonce).putInt((int) issued.getEpochSecond()).putInt((int) expires.getEpochSecond());
        sized(message, bytes(room));
        sized(message, bytes(uid));
        message.putShort((short) 5);
        for (short capability : new short[] { 0, 1, 2, 3, 4 }) {
            message.putShort(capability).putInt((int) expires.getEpochSecond());
        }
        byte[] data = new byte[message.position()];
        message.flip().get(data);
        byte[] signature = hmac(bytes(appKey), data);
        var signed = ByteBuffer.allocate(data.length + signature.length + 4).order(ByteOrder.LITTLE_ENDIAN);
        sized(signed, data);
        sized(signed, signature);
        return "001" + appId + Base64.getEncoder().encodeToString(signed.array());
    }

    private static void sized(ByteBuffer buffer, byte[] data) {
        buffer.putShort((short) data.length).put(data);
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
    }

    private static URI endpoint(String raw) {
        var parsed = URI.create(raw);
        boolean vendor = "https".equals(parsed.getScheme()) && API_HOST.equals(parsed.getHost()) && parsed.getPort() == -1;
        boolean loopback = "http".equals(parsed.getScheme())
                && ("127.0.0.1".equals(parsed.getHost()) || "localhost".equals(parsed.getHost()));
        if (!(vendor || loopback) || parsed.getUserInfo() != null || parsed.getQuery() != null || parsed.getFragment() != null
                || !Set.of("", "/").contains(parsed.getPath())) {
            throw new IllegalArgumentException("RTC OpenAPI URL must be the provider endpoint or loopback for tests");
        }
        return URI.create(parsed.getScheme() + "://" + parsed.getRawAuthority());
    }

    static final class Unavailable extends RuntimeException {}
}
