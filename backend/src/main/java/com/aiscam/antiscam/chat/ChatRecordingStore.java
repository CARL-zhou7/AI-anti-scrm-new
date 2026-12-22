package com.aiscam.antiscam.chat;

import com.volcengine.tos.TOSV2;
import com.volcengine.tos.TOSV2ClientBuilder;
import com.volcengine.tos.model.object.GetObjectV2Input;
import java.io.IOException;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ChatRecordingStore {
    private final boolean enabled;
    private final String account;
    private final String bucket;
    private final int region;
    private final TOSV2 tos;

    ChatRecordingStore(@Value("${app.chat.recording-enabled:false}") boolean enabled,
            @Value("${app.chat.recording-tos-account:}") String account,
            @Value("${app.chat.recording-tos-bucket:}") String bucket,
            @Value("${app.chat.recording-tos-region:0}") int region,
            @Value("${app.chat.recording-tos-endpoint:}") String endpoint,
            @Value("${app.chat.recording-tos-region-name:cn-beijing}") String regionName,
            @Value("${app.chat.recording-tos-access-key:}") String access,
            @Value("${app.chat.recording-tos-secret-key:}") String secret) {
        this.enabled = enabled;
        this.account = account;
        this.bucket = bucket;
        this.region = region;
        if (enabled && (account.isBlank() || bucket.isBlank() || endpoint.isBlank() || access.isBlank() || secret.isBlank())) {
            throw new IllegalArgumentException("Call recording requires private TOS storage settings");
        }
        if (enabled) {
            var config = com.volcengine.tos.TOSClientConfiguration.builder().build();
            config.setEndpoint(endpoint);
            config.setRegion(regionName);
            config.setCredentials(new com.volcengine.tos.auth.StaticCredentials(access, secret));
            var uri = java.net.URI.create(endpoint);
            if ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost())) config.setCustomDomain(true);
            config.setTransportConfig(new com.volcengine.tos.transport.TransportConfig().setConnectTimeoutMills(3000)
                    .setReadTimeoutMills(10000).setMaxRetryCount(0));
            this.tos = new TOSV2ClientBuilder().build(config);
        } else this.tos = null;
    }

    boolean enabled() { return enabled; }
    boolean matches(String candidate) { return bucket.equals(candidate); }
    Map<String, Object> storage() {
        return Map.of("Type", 0, "TosConfig", Map.of("AccountId", account, "Bucket", bucket, "Region", region));
    }

    byte[] download(String key) {
        try (var object = tos.getObject(new GetObjectV2Input().setBucket(bucket).setKey(key))) {
            var bytes = object.getContent().readNBytes(5 * 1024 * 1024 + 1);
            if (bytes.length > 5 * 1024 * 1024) throw new ChatRtcProvider.Unavailable();
            return bytes;
        } catch (IOException | com.volcengine.tos.TosException error) {
            throw new ChatRtcProvider.Unavailable();
        }
    }
}
