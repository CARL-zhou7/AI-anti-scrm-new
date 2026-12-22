package com.aiscam.antiscam.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatRecordingTest {
    @Test
    void callbackAuthenticatesTheOriginalEventAndRejectsTamperingAndStaleDelivery() {
        var event = new ObjectMapper().createObjectNode();
        event.put("EventType", "SegmentRealTimeData"); event.put("EventData", "{\"TaskId\":\"fixture\"}");
        event.put("EventTime", Instant.now().toString()); event.put("EventId", "fixture-1");
        event.put("AppId", "fixture-app"); event.put("Version", "2023-11-01"); event.put("Nonce", "test");
        var values = new ArrayList<String>();
        event.properties().forEach(entry -> values.add(entry.getValue().asText()));
        values.add("fixture-callback-secret"); values.sort(String::compareTo);
        event.put("Signature", HexFormat.of().formatHex(ChatService.hash(String.join("", values))));
        assertDoesNotThrow(() -> ChatRecordings.verify(event, "fixture-callback-secret"));
        var tampered = event.deepCopy().put("EventData", "{}");
        assertThrows(ApiException.class, () -> ChatRecordings.verify(tampered, "fixture-callback-secret"));
        assertThrows(ApiException.class, () -> ChatRecordings.verify(event, "other-key"));
        assertThrows(ApiException.class, () -> ChatRecordings.verify(event.deepCopy().put("EventTime", "2020-01-01T00:00:00Z"), "fixture-callback-secret"));
    }

    @Test
    void mixedPlaybackRetainsAbsoluteOffsetsAndOverlappingSpeakers() {
        byte[] a = constant(1000, 100);
        byte[] b = constant(2000, 100);
        var mixed = ByteBuffer.wrap(ChatAudio.mix(List.of(new ChatAudio.Clip(100, a), new ChatAudio.Clip(150, b)), 100, 200))
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(44 + 200 * 32, mixed.capacity());
        assertEquals(1000, mixed.getShort(44));
        assertEquals(3000, mixed.getShort(44 + 60 * 32));
        assertEquals(2000, mixed.getShort(44 + 120 * 32));
        assertEquals(0, mixed.getShort(44 + 170 * 32));
    }

    private static byte[] constant(int value, int ms) {
        var data = ByteBuffer.allocate(44 + ms * 32).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 44; i < data.capacity(); i += 2) data.putShort(i, (short) value);
        return data.array();
    }
}
