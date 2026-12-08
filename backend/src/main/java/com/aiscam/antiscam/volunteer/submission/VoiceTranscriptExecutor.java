package com.aiscam.antiscam.volunteer.submission;

import java.nio.file.Files;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Executes private audio transcription jobs. The production adapter is intentionally absent. */
@Service
public class VoiceTranscriptExecutor {
    private final DomainJobRepository jobs;
    private final VoiceTranscriptRepository transcripts;
    private final VoiceAudioStore store;
    private final TranscriptionClient client;
    private final int batch;
    private final long backoffSeconds;

    VoiceTranscriptExecutor(DomainJobRepository jobs, VoiceTranscriptRepository transcripts, VoiceAudioStore store,
                            TranscriptionClient client,
                            @Value("${app.v4.transcription.batch:5}") int batch,
                            @Value("${app.v4.transcription.retry-backoff-seconds:30}") long backoffSeconds) {
        this.jobs = jobs;
        this.transcripts = transcripts;
        this.store = store;
        this.client = client;
        this.batch = Math.max(1, Math.min(batch, 20));
        this.backoffSeconds = Math.max(1, backoffSeconds);
    }

    public int runOnce() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        int handled = 0;
        for (var claim : jobs.claim("VOICE_TRANSCRIPT", batch, now, now.plusSeconds(120))) {
            handled++;
            Long id = ref(claim.payloadRef());
            var row = id == null ? java.util.Optional.<VoiceTranscriptRepository.Row>empty() : transcripts.find(id);
            if (row.isEmpty()) {
                jobs.failed(claim, now, "TRANSCRIPT_MISSING");
                continue;
            }
            var transcript = row.get();
            if (!"PENDING".equals(transcript.status())) {
                jobs.succeeded(claim, now);
                continue;
            }
            if (transcript.expiresAt().isBefore(now)) {
                transcripts.expired(transcript.id(), now);
                jobs.succeeded(claim, now);
                continue;
            }
            try {
                String text = client.transcribe(store.path(transcript.audioRef()), transcript.mimeType());
                if (text == null || text.isBlank()) {
                    fail(claim, transcript, "ASR_EMPTY", now);
                    continue;
                }
                if (text.codePointCount(0, text.length()) > 32000) text = text.substring(0, 32000);
                if (transcripts.ready(transcript.id(), text, now, claim.id(), claim.generation())) {
                    jobs.succeeded(claim, now);
                }
            } catch (TranscriptionUnavailableException unavailable) {
                fail(claim, transcript, unavailable.code(), now);
            } catch (AsrException failure) {
                if (failure.retryable() && claim.attempts() < 3) {
                    jobs.retry(claim, now, now.plusSeconds(backoffSeconds * claim.attempts()), failure.code());
                } else {
                    fail(claim, transcript, failure.code(), now);
                }
            } catch (RuntimeException failure) {
                if (claim.attempts() < 3) {
                    jobs.retry(claim, now, now.plusSeconds(backoffSeconds * claim.attempts()), "ASR_FAILED");
                } else {
                    fail(claim, transcript, "ASR_FAILED", now);
                }
            }
        }
        return handled;
    }

    private void fail(DomainJobRepository.Claim claim, VoiceTranscriptRepository.Row transcript, String code,
                      Instant now) {
        if (transcripts.failed(transcript.id(), code, now, claim.id(), claim.generation())) {
            jobs.failed(claim, now, code);
        }
    }

    static Long ref(String value) {
        if (value == null || !value.matches("voice_transcript:[1-9][0-9]{0,19}")) return null;
        try { return Long.parseLong(value.substring("voice_transcript:".length())); }
        catch (NumberFormatException ex) { return null; }
    }
}
