package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatAnalysisModels.*;

import com.aiscam.antiscam.chat.ChatSources.SourceRow;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ChatTranscripts {
    static final String JOB = "IM_TRANSCRIBE";
    private final JdbcClient jdbc;
    private final ChatService chat;
    private final ChatSources sources;
    private final ChatProcessingConfig config;
    private final DomainJobRepository jobs;
    private final ApplicationEventPublisher events;

    ChatTranscripts(JdbcClient jdbc, ChatService chat, ChatSources sources, ChatProcessingConfig config, DomainJobRepository jobs,
                    ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.chat = chat;
        this.sources = sources;
        this.config = config;
        this.jobs = jobs;
        this.events = events;
    }

    @Transactional
    Transcript request(long actor, TranscriptRequest body) {
        if (body.sourceType() != Source.VOICE || config.asr() == null) throw unavailable();
        var original = sources.message(ChatService.id(body.sourceId()), actor);
        var pair = sources.lock(original.dialog(), actor);
        var source = sources.message(original.id(), actor);
        if (!source.voice()) throw ApiException.notFound();
        sources.requireActive(pair);
        var receipt = chat.receipt(actor, JOB, source.id(), body.requestKey(), Boolean.toString(body.retryMissing()));
        if (receipt.resourceId().isPresent()) return view(find(receipt.resourceId().orElseThrow()), source);
        var row = requestLocked(source, body.retryMissing(), true);
        chat.saveReceipt(receipt, row.id());
        return view(row, source);
    }

    Transcript get(long actor, long transcriptId) {
        var row = find(transcriptId);
        var source = sources.message(row.message(), actor);
        if (!row.requestedInChat()) {
            sources.authorize(chat.memberDialog(source.dialog(), actor), source.sentAt(), false, true);
        }
        return view(row, source);
    }

    Row requestLocked(SourceRow source, boolean retryFailed) {
        return requestLocked(source, retryFailed, false);
    }

    private Row requestLocked(SourceRow source, boolean retryFailed, boolean requestedInChat) {
        var existing = forMessage(source.id());
        if (existing.isPresent()) {
            var row = existing.orElseThrow();
            if (requestedInChat && !row.requestedInChat()) {
                jdbc.sql("UPDATE im_transcript SET requested_in_chat=TRUE WHERE id=?").param(row.id()).update();
                row = find(row.id());
            }
            boolean retry = retryFailed && "FAILED".equals(row.status());
            boolean reopen = requestedInChat && "EXPIRED".equals(row.status());
            if (!retry && !reopen) return row;
            jdbc.sql("UPDATE im_transcript SET generation=generation+1,status='QUEUED',text=NULL,error_code=NULL WHERE id=?")
                    .param(row.id()).update();
            enqueue(row.id(), row.generation() + 1);
            return find(row.id());
        }
        long id = chat.insert("INSERT INTO im_transcript (message_id,status,requested_in_chat) VALUES (?,'QUEUED',?)",
                source.id(), requestedInChat);
        enqueue(id, 1);
        return find(id);
    }

    Optional<Row> forMessage(long message) {
        return jdbc.sql("SELECT * FROM im_transcript WHERE message_id=?").param(message)
                .query(ChatTranscripts::row).optional();
    }

    @Transactional
    byte[] prepare(DomainJobRepository.Claim claim) {
        long id = Long.parseLong(claim.payloadRef());
        var pair = lockSource(id);
        var row = find(id);
        if (!current(row, claim)) return null;
        var original = sharedSource(pair, row);
        if (original == null) {
            finishLocked(row, pair, claim, null, false, "SOURCE_UNAVAILABLE");
            return null;
        }
        if (!jobs.renew(claim, 100)) return null;
        jdbc.sql("UPDATE im_transcript SET status='RUNNING' WHERE id=?").param(row.id()).update();
        return chat.voice(original.viewer(), row.message());
    }

    @Transactional
    void finish(DomainJobRepository.Claim claim, String text, boolean retry, String error) {
        long id = Long.parseLong(claim.payloadRef());
        var pair = lockSource(id);
        var row = find(id);
        if (!current(row, claim)) return;
        if (sharedSource(pair, row) == null) finishLocked(row, pair, claim, null, false, "SOURCE_UNAVAILABLE");
        else finishLocked(row, pair, claim, text, retry, error);
    }

    private void finishLocked(Row row, ChatService.Pair pair, DomainJobRepository.Claim claim,
                              String text, boolean retry, String error) {
        String status;
        if (error == null) {
            if (!jobs.succeededIfCurrent(claim)) return;
            status = "READY";
        } else if (retry && claim.attempts() < 3) {
            if (!jobs.retryIfCurrent(claim, 2, error)) return;
            status = "QUEUED";
        } else {
            if (!jobs.failedIfCurrent(claim, error)) return;
            status = "SOURCE_UNAVAILABLE".equals(error) ? "EXPIRED" : "FAILED";
        }
        jdbc.sql("UPDATE im_transcript SET status=?,text=?,error_code=? WHERE id=?")
                .params(status, text, error, row.id()).update();
        var frame = Map.<String, Object>of("type", "source.changed", "sourceType", "VOICE", "sourceId", Long.toString(row.message()));
        for (long actor : new long[] { pair.low(), pair.high() }) events.publishEvent(new ChatService.Push(actor, frame));
    }

    private ChatService.Pair lockSource(long transcriptId) {
        var pair = jdbc.sql("""
                SELECT m.dialog_id,d.low_user_id FROM im_transcript t JOIN im_message m ON m.id=t.message_id
                JOIN im_dialog d ON d.id=m.dialog_id WHERE t.id=?
                """).param(transcriptId).query((r, i) -> new long[] { r.getLong(1), r.getLong(2) })
                .optional().orElseThrow(ApiException::notFound);
        return sources.lock(pair[0], pair[1]);
    }

    private Shared sharedSource(ChatService.Pair pair, Row row) {
        try {
            sources.requireActive(pair);
            for (long viewer : new long[] { pair.low(), pair.high() }) {
                try {
                    var message = sources.message(row.message(), viewer);
                    if (!message.voice()) return null;
                    if (!row.requestedInChat()) sources.authorize(pair, message.sentAt(), false, true);
                    return new Shared(viewer);
                } catch (ApiException e) {
                    if (e.status != 404) return null;
                }
            }
        } catch (ApiException e) { return null; }
        return null;
    }

    private void enqueue(long id, int generation) {
        jobs.enqueue(JOB, key(id, generation), Long.toString(id), Instant.now());
    }

    private static boolean current(Row row, DomainJobRepository.Claim claim) {
        return key(row.id(), row.generation()).equals(claim.businessKey())
                && ("QUEUED".equals(row.status()) || "RUNNING".equals(row.status()));
    }

    private static String key(long id, int generation) { return id + ":" + generation; }

    private Row find(long id) {
        return jdbc.sql("SELECT * FROM im_transcript WHERE id=?").param(id).query(ChatTranscripts::row)
                .optional().orElseThrow(ApiException::notFound);
    }

    private static Row row(ResultSet r, int i) throws SQLException {
        return new Row(r.getLong("id"), r.getLong("message_id"), r.getInt("generation"), r.getString("status"),
                r.getString("text"), r.getString("error_code"), r.getBoolean("requested_in_chat"));
    }

    private static Transcript view(Row row, SourceRow source) {
        var chunks = row.text() == null || row.text().isBlank() ? List.<Utterance>of() :
                List.of(new Utterance(Long.toString(row.id()), Long.toString(source.author()), 0, source.duration(),
                        row.text(), "UNCERTAIN"));
        var gaps = "FAILED".equals(row.status()) ? List.of(gap(source, row)) : List.<Gap>of();
        return new Transcript(Long.toString(row.id()), Source.VOICE, Long.toString(row.message()),
                Integer.toString(row.generation()), row.status(), chunks, gaps);
    }

    static Gap gap(SourceRow source, Row row) {
        return new Gap(row.error() == null ? "TRANSCRIPT_UNAVAILABLE" : row.error(), "FAILED".equals(row.status()),
                Long.toString(source.id()), Long.toString(source.author()), 0, source.duration());
    }

    static ApiException unavailable() {
        return new ApiException(503, "SERVICE_UNAVAILABLE", "该来源处理尚未开放");
    }

    record Row(long id, long message, int generation, String status, String text, String error, boolean requestedInChat) {
        boolean waiting() { return "QUEUED".equals(status) || "RUNNING".equals(status); }
    }
    private record Shared(long viewer) {}
}
