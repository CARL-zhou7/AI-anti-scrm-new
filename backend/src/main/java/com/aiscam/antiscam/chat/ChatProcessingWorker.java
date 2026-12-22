package com.aiscam.antiscam.chat;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.AsrException;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import com.aiscam.antiscam.volunteer.submission.TranscriptionUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

@Component
class ChatProcessingWorker {
    private static final Logger log = LoggerFactory.getLogger(ChatProcessingWorker.class);
    private final ChatProcessingConfig config;
    private final ChatTranscripts transcripts;
    private final ChatAnalysis analysis;
    private final ChatRiskModel model;
    private final DomainJobRepository jobs;
    private final JdbcClient jdbc;

    ChatProcessingWorker(ChatProcessingConfig config, ChatTranscripts transcripts, ChatAnalysis analysis,
                         ChatRiskModel model, DomainJobRepository jobs, JdbcClient jdbc) {
        this.config = config;
        this.transcripts = transcripts;
        this.analysis = analysis;
        this.model = model;
        this.jobs = jobs;
        this.jdbc = jdbc;
    }

    @Bean("chatProcessingScheduler")
    static ThreadPoolTaskScheduler scheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("chat-processing-");
        return scheduler;
    }

    @Scheduled(scheduler = "chatProcessingScheduler", fixedDelay = 1200)
    void transcribe() {
        if (config.asr() == null) return;
        for (var claim : jobs.claim(ChatTranscripts.JOB, 1, 100)) {
            try {
                byte[] audio = transcripts.prepare(claim);
                if (audio == null) continue;
                String text;
                try { text = config.asr().transcribe(audio, "audio/wav"); }
                catch (AsrException e) {
                    transcripts.finish(claim, null, e.retryable(), e.code());
                    continue;
                } catch (TranscriptionUnavailableException e) {
                    transcripts.finish(claim, null, false, "ASR_UNAVAILABLE");
                    continue;
                }
                if (text.codePointCount(0, text.length()) > 4000) {
                    transcripts.finish(claim, null, false, "ASR_RESPONSE_INVALID");
                } else transcripts.finish(claim, text, false, null);
            } catch (RuntimeException e) {
                failUnexpected(claim, e);
            }
        }
    }

    @Scheduled(scheduler = "chatProcessingScheduler", fixedDelay = 1200)
    void analyze() {
        if (config.model() == null) return;
        for (var claim : jobs.claim(ChatAnalysis.JOB, 1, 100)) {
            try {
                var input = analysis.prepare(claim);
                if (input == null) continue;
                ChatRiskModel.Result result;
                try { result = model.analyze(input); }
                catch (ChatRiskModel.Failure failure) {
                    analysis.finish(claim, null, failure);
                    continue;
                }
                analysis.finish(claim, result, null);
            } catch (RuntimeException e) {
                failUnexpected(claim, e);
            }
        }
    }

    @Scheduled(scheduler = "chatProcessingScheduler", fixedDelay = 60000)
    void cleanUp() {
        jdbc.sql("""
                DELETE a FROM ca_analysis a JOIN im_dialog d ON d.id=a.dialog_id
                WHERE a.expires_at<=NOW(3) OR (a.call_id IS NULL AND a.status='COMPLETED' AND
                  (a.policy_version<>? OR (SELECT COUNT(DISTINCT c.user_id) FROM im_consent c
                     WHERE c.user_id IN (d.low_user_id,d.high_user_id)
                       AND c.policy_version=a.policy_version AND c.analysis=TRUE AND (a.voice=FALSE OR c.transcription=TRUE)
                       AND c.granted_at<(SELECT MIN(m.sent_at) FROM ca_input i JOIN im_message m ON m.id=i.message_id
                         WHERE i.analysis_id=a.id)
                       AND NOT EXISTS (SELECT 1 FROM im_consent later WHERE later.user_id=c.user_id AND later.version>c.version
                         AND (later.analysis=FALSE OR a.voice=TRUE AND later.transcription=FALSE
                              OR later.policy_version<>c.policy_version)))<>2))
                """).param(config.policyVersion()).update();
        jdbc.sql("""
                DELETE n FROM im_notice n JOIN ca_input i ON i.analysis_id=n.analysis_id
                JOIN im_message_hidden h ON h.message_id=i.message_id AND h.user_id=n.recipient_id
                """).update();
        jdbc.sql("""
                DELETE r FROM ca_report r JOIN ca_input i ON i.analysis_id=r.analysis_id
                JOIN im_message_hidden h ON h.message_id=i.message_id AND h.user_id=r.recipient_id
                """).update();
        jdbc.sql("""
                UPDATE im_transcript t JOIN im_message m ON m.id=t.message_id
                JOIN im_dialog d ON d.id=m.dialog_id
                SET t.text=NULL,t.status='EXPIRED',t.error_code='SOURCE_UNAVAILABLE'
                WHERE t.status<>'EXPIRED' AND (m.kind='DELETED' OR
                  (t.requested_in_chat=FALSE AND (SELECT COUNT(DISTINCT c.user_id) FROM im_consent c
                   WHERE c.user_id IN (d.low_user_id,d.high_user_id)
                     AND c.policy_version=? AND c.transcription=TRUE AND c.granted_at<m.sent_at
                     AND NOT EXISTS (SELECT 1 FROM im_consent later WHERE later.user_id=c.user_id
                       AND later.version>c.version AND (later.transcription=FALSE OR later.policy_version<>c.policy_version)))<>2))
                """).param(config.policyVersion()).update();
    }

    private void failUnexpected(DomainJobRepository.Claim claim, RuntimeException error) {
        if (error instanceof ApiException api && api.status == 404) {
            jobs.failedIfCurrent(claim, "SOURCE_UNAVAILABLE");
            return;
        }
        log.warn("Chat task failed kind={} job={} error={}", claim.kind(), claim.id(), error.getClass().getSimpleName());
        // The lease will recover infrastructure failures without losing the saved source or progress.
    }
}
