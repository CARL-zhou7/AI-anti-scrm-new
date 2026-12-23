package com.aiscam.antiscam.volunteer.submission;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

class VoiceTranscriptAccessTest {
    private static final String REQUEST_KEY = "00000000-0000-4000-8000-000000000001";
    private final Account admin = new Account("7", "admin", UserRole.ADMIN, 0);
    private final SubmissionAccess access = mock(SubmissionAccess.class);
    private final VoiceTranscriptRepository transcripts = mock(VoiceTranscriptRepository.class);
    private final VoiceAudioStore store = mock(VoiceAudioStore.class);
    private final VoiceTranscriptService service = new VoiceTranscriptService(access, transcripts, store);

    private static VoiceTranscriptRepository.Row row(long id, String purpose, String status) {
        return new VoiceTranscriptRepository.Row(id, 7, purpose, "1", status, "ref", "audio/webm", 4,
                "转录文本", null, Instant.now().plusSeconds(600));
    }

    @Test
    void administratorsCanUploadAndReadOnlyReverseVoiceDrafts() throws Exception {
        when(access.account(admin, true, false, true)).thenReturn(7L);
        when(access.account(admin, false, false, true)).thenReturn(7L);
        var request = mock(MultipartHttpServletRequest.class);
        var audio = mock(MultipartFile.class);
        when(request.getFileMap()).thenReturn(Map.of("audio", audio));
        when(request.getParameterMap()).thenReturn(Map.of("purpose", new String[]{"REVERSE"}, "requestKey", new String[]{REQUEST_KEY}));
        when(audio.getContentType()).thenReturn("audio/webm");
        when(audio.isEmpty()).thenReturn(false);
        when(audio.getSize()).thenReturn(4L);
        when(audio.getBytes()).thenReturn(new byte[]{1, 2, 3, 4});
        when(transcripts.receipt("USER:7", "POST /voice-transcripts", REQUEST_KEY)).thenReturn(Optional.empty());
        when(store.store(any(), eq("webm"))).thenReturn("ref");
        when(transcripts.create(eq(7L), eq("REVERSE"), eq("ref"), eq("audio/webm"), eq(4L), any(),
                eq("USER:7"), eq("POST /voice-transcripts"), eq(REQUEST_KEY), any(), any())).thenReturn(12L);
        when(transcripts.find(12L)).thenReturn(Optional.of(row(12, "REVERSE", "READY")));

        var uploaded = service.upload(admin, request);
        assertEquals("12", uploaded.transcriptId());
        assertEquals("转录文本", uploaded.text());
        assertEquals("转录文本", service.get(admin, "12").text());
        verify(access).account(admin, true, false, true);
        verify(access).account(admin, false, false, true);
    }

    @Test
    void administratorsCannotUseVoiceDraftsForOtherPurposes() {
        var request = mock(MultipartHttpServletRequest.class);
        when(request.getFileMap()).thenReturn(Map.of("audio", mock(MultipartFile.class)));
        when(request.getParameterMap()).thenReturn(Map.of("purpose", new String[]{"SUBMISSION"}, "requestKey", new String[]{REQUEST_KEY}));
        var upload = assertThrows(ApiException.class, () -> service.upload(admin, request));
        assertEquals(404, upload.status);

        when(access.account(admin, false, false, true)).thenReturn(7L);
        when(transcripts.find(13L)).thenReturn(Optional.of(row(13, "SUBMISSION", "READY")));
        var read = assertThrows(ApiException.class, () -> service.get(admin, "13"));
        assertEquals(404, read.status);
    }
}
