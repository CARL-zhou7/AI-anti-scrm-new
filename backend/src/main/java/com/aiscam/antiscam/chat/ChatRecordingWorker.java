package com.aiscam.antiscam.chat;

import com.aiscam.antiscam.volunteer.submission.AsrException;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import com.aiscam.antiscam.volunteer.submission.TranscriptionUnavailableException;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

@Component
class ChatRecordingWorker {
    private static final Logger log = LoggerFactory.getLogger(ChatRecordingWorker.class);
    private final ChatRecordings recordings;
    private final ChatRecordingStore store;
    private final ChatRtcProvider rtc;
    private final ChatAudio audio;
    private final ChatProcessingConfig processing;
    private final DomainJobRepository jobs;

    ChatRecordingWorker(ChatRecordings recordings, ChatRecordingStore store, ChatRtcProvider rtc, ChatAudio audio,
                        ChatProcessingConfig processing, DomainJobRepository jobs) {
        this.recordings = recordings; this.store = store; this.rtc = rtc; this.audio = audio;
        this.processing = processing; this.jobs = jobs;
    }

    @Bean("chatRecordingScheduler")
    static ThreadPoolTaskScheduler scheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("chat-recording-");
        return scheduler;
    }

    @Scheduled(scheduler = "chatRecordingScheduler", fixedDelay = 1800)
    void reconcile() {
        for (long call : recordings.pending()) {
            try {
                var task = recordings.task(call);
                if (task.stop() != null) {
                    if (!task.confirmed()) {
                        try { rtc.stopRecording(task.room(), task.task()); recordings.stopped(task); }
                        catch (ChatRtcProvider.Unavailable error) {
                            var state = rtc.recordingTask(task.room(), task.task()).path("Status").asInt();
                            if (state == 3 || state == 4) recordings.stopped(task);
                        }
                    }
                    recordings.settle(task);
                } else if ("STARTING".equals(task.status())) {
                    try {
                        // The same persisted task ID is reused after ambiguous responses or a process restart.
                        try { rtc.startRecording(task.room(), task.task(), task.uids(), store.storage()); }
                        catch (ChatRtcProvider.Unavailable ignored) { /* Query before deciding whether start failed. */ }
                        var observed = rtc.recordingTask(task.room(), task.task());
                        if (observed.path("Status").asInt() == 2 && observed.path("StartTime").asLong() > 0) {
                            recordings.started(task, Instant.ofEpochMilli(observed.path("StartTime").asLong()));
                        } else recordings.failedStart(task);
                    } catch (ChatRtcProvider.Unavailable error) { recordings.failedStart(task); }
                }
            } catch (RuntimeException error) {
                log.warn("Recording reconciliation pending call={} error={}", call, error.getClass().getSimpleName());
            }
        }
    }

    @Scheduled(scheduler = "chatRecordingScheduler", fixedDelay = 1200)
    void importAudio() {
        for (var claim : jobs.claim(ChatRecordings.IMPORT, 1, 100)) {
            try {
                var input = recordings.prepareImport(claim);
                if (input == null) continue;
                try {
                    recordings.imported(claim, audio.recording(store.download(input.key()), input.trim(), input.duration()), null);
                } catch (RuntimeException error) { recordings.imported(claim, null, "RECORDING_DOWNLOAD_FAILED"); }
            } catch (RuntimeException error) {
                log.warn("Recording import pending job={} error={}", claim.id(), error.getClass().getSimpleName());
            }
        }
    }

    @Scheduled(scheduler = "chatRecordingScheduler", fixedDelay = 1200)
    void transcribe() {
        if (processing.asr() == null) return;
        for (var claim : jobs.claim(ChatRecordings.TRANSCRIBE, 1, 100)) {
            try {
                byte[] bytes = recordings.prepareTranscript(claim);
                if (bytes == null) continue;
                try {
                    String text = processing.asr().transcribe(bytes, "audio/wav");
                    if (text.codePointCount(0, text.length()) > 4000) recordings.finishTranscript(claim, null, false, "ASR_RESPONSE_INVALID");
                    else recordings.finishTranscript(claim, text, false, null);
                } catch (AsrException error) { recordings.finishTranscript(claim, null, error.retryable(), error.code()); }
                catch (TranscriptionUnavailableException error) { recordings.finishTranscript(claim, null, false, "ASR_UNAVAILABLE"); }
            } catch (RuntimeException error) {
                log.warn("Call transcription pending job={} error={}", claim.id(), error.getClass().getSimpleName());
            }
        }
    }

    @Scheduled(scheduler = "chatRecordingScheduler", fixedDelay = 60000)
    void cleanUp() { recordings.cleanUp(); }
}
