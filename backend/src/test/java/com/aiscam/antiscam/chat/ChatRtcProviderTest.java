package com.aiscam.antiscam.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ChatRtcProviderTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void acceptsLiveRoomMembershipAndTheDocumentedField() throws Exception {
        var response = json.readTree("""
                {"RoomExists":true,"VisibleUserList":[{"UserID":"caller","DeviceType":"web"},
                {"UserId":"callee"}],"InvisibleUserList":[{"UserId":"slicer","MediaProcessingType":29}],"TotalUser":3}
                """);
        assertEquals(Set.of("caller", "callee", "slicer"), ChatRtcProvider.onlineUsers(response, false));
        assertEquals(Set.of("caller", "callee"), ChatRtcProvider.onlineUsers(response, true));
    }

    @Test
    void rejectsConflictingIdentityFields() throws Exception {
        var response = json.readTree("""
                {"RoomExists":true,"VisibleUserList":[{"UserID":"caller","UserId":"someone-else"}]}
                """);
        assertThrows(ChatRtcProvider.Unavailable.class, () -> ChatRtcProvider.onlineUsers(response, false));
    }
}
