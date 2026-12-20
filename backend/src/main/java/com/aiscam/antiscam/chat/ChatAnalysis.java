package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatAnalysisModels.*;

import com.aiscam.antiscam.chat.ChatSources.SourceRow;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ChatAnalysis {
    static final String JOB = "CA_ANALYZE";
    private final ChatService chat;
    private final ChatSources sources;
    private final ChatTranscripts transcripts;
    private final ChatRecordings recordings;
    private final ChatReports reports;
    private final ChatProcessingConfig processing;
    private final DomainJobRepository jobs;
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    ChatAnalysis(ChatService chat, ChatSources sources, ChatTranscripts transcripts, ChatReports reports,
                 ChatProcessingConfig processing, DomainJobRepository jobs, JdbcClient jdbc, ObjectMapper json, ChatRecordings recordings) {
        this.chat = chat;
        this.sources = sources;
        this.transcripts = transcripts;
        this.recordings = recordings;
        this.reports = reports;
        this.processing = processing;
        this.jobs = jobs;
        this.jdbc = jdbc;
        this.json = json;
    }

    Preview preview(long actor, Selection input) {
        long dialog = validate(input, true);
        if (input.sourceType() == Source.CALL) dialog = sources.callDialog(dialog, actor);
        var pair = chat.memberDialog(dialog, actor);
        var rows = checkedSelection(actor, pair, input);
        int required = (int) rows.stream().filter(SourceRow::voice)
                .filter(row -> row.callId() == null ? !transcripts.forMessage(row.id()).map(t -> "READY".equals(t.status())).orElse(false)
                        : !"READY".equals(recordings.transcript(row.id()).status())).count();
        return new Preview(rows.size(), required, input.sourceType() == Source.CALL ? 0 : sources.excludedCalls(actor, pair, input));
    }

    @Transactional
    Analysis create(long actor, Selection input) {
        long dialog = validate(input, false);
        if (input.sourceType() == Source.CALL) dialog = sources.callDialog(dialog, actor);
        var pair = sources.lock(dialog, actor);
        sources.requireActive(pair);
        var receipt = chat.receipt(actor, JOB, dialog, input.requestKey(), selectionKey(input));
        if (receipt.resourceId().isPresent()) return get(actor, receipt.resourceId().orElseThrow());
        var rows = checkedSelection(actor, pair, input);
        if (input.sourceType() == Source.CALL) {
            var previous = recentCall(actor, ChatService.id(input.callId()));
            if (previous != null && !List.of("FAILED", "CANCELED").contains(previous.status())) return previous;
        }
        boolean voice = input.sourceType() == Source.CALL || rows.stream().anyMatch(SourceRow::voice);
        long id = chat.insert("""
                INSERT INTO ca_analysis (requester_id,dialog_id,policy_version,status,voice,expires_at,call_id)
                VALUES (?,?,?,'QUEUED',?,DATE_ADD(NOW(3),INTERVAL 30 DAY),?)
                """, actor, dialog, processing.policyVersion(), voice, input.sourceType() == Source.CALL ? ChatService.id(input.callId()) : null);
        boolean waitRecording = input.sourceType() == Source.CALL && "FINALIZING".equals(callsRecordingStatus(ChatService.id(input.callId())));
        for (var row : waitRecording ? List.<SourceRow>of() : rows) {
            jdbc.sql(row.callId() == null ? "INSERT INTO ca_input (analysis_id,message_id) VALUES (?,?)"
                    : "INSERT INTO ca_call_input (analysis_id,slice_id) VALUES (?,?)").params(id, row.id()).update();
        }
        chat.saveReceipt(receipt, id);
        enqueue(find(id));
        return view(find(id));
    }

    Analysis get(long actor, long id) {
        var row = mine(actor, id);
        if (!row.gaps().isEmpty()) {
            try { currentSources(row, chat.memberDialog(row.dialog(), actor)); }
            catch (ApiException e) {
                return new Analysis(Long.toString(id), row.call() == null ? Source.MESSAGES : Source.CALL, row.status(), Integer.toString(row.version()),
                        row.partial(), List.of(), "SOURCE_UNAVAILABLE", row.createdAt());
            }
        }
        return view(row);
    }

    @Transactional
    Analysis action(long actor, long id, AnalysisAction body) {
        var prior = mine(actor, id);
        var pair = sources.lock(prior.dialog(), actor);
        var row = mine(actor, id);
        var receipt = chat.receipt(actor, "CA_ACTION", id, body.requestKey(), body.expectedVersion() + "|" + body.action());
        if (receipt.resourceId().isPresent()) return view(row);
        if (!Integer.toString(row.version()).equals(body.expectedVersion())) {
            throw new ApiException(409, "VERSION_CONFLICT", "分析状态已变化，请刷新后再试",
                    Map.of("fieldErrors", List.of(), "currentVersion", Integer.toString(row.version())));
        }
        if (row.terminal()) throw state();
        if (body.action() == Action.CANCEL) {
            jdbc.sql("UPDATE ca_analysis SET status='CANCELED',version=version+1,gaps=NULL WHERE id=?").param(id).update();
        } else {
            if (!"NEEDS_DECISION".equals(row.status())) throw state();
            var messages = currentSources(row, pair);
            boolean partial = body.action() == Action.CONTINUE_PARTIAL;
            if (partial && messages.stream().noneMatch(this::usable)) throw state();
            if (!partial) {
                if (row.gaps().stream().noneMatch(Gap::retryable)) throw state();
                messages.stream().filter(SourceRow::voice).forEach(source -> requestTranscript(source, true));
            }
            jdbc.sql("UPDATE ca_analysis SET status='QUEUED',version=version+1,partial=?,gaps=NULL WHERE id=?")
                    .params(partial, id).update();
            enqueue(find(id));
        }
        chat.saveReceipt(receipt, id);
        return view(find(id));
    }

    @Transactional
    ChatRiskModel.Input prepare(DomainJobRepository.Claim claim) {
        var initial = find(Long.parseLong(claim.payloadRef()));
        var pair = sources.lock(initial.dialog(), initial.actor());
        var row = find(initial.id());
        if (!current(row, claim)) {
            jobs.succeededIfCurrent(claim);
            return null;
        }
        final List<SourceRow> entries;
        if (row.call() != null) {
            try { sources.authorizeCall(pair, row.call(), row.actor()); }
            catch (ApiException e) { end(claim, row, "SOURCE_UNAVAILABLE"); return null; }
            if ("FINALIZING".equals(callsRecordingStatus(row.call()))) {
                if (jobs.retryIfCurrent(claim, 3, "WAITING_FOR_RECORDING")) status(row.id(), "PREPARING", null, List.of());
                return null;
            }
            if (sources.frozenCount(row.id()) == 0) {
                for (var source : sources.callSelection(row.call(), row.actor())) {
                    jdbc.sql("INSERT INTO ca_call_input(analysis_id,slice_id) VALUES (?,?)").params(row.id(), source.id()).update();
                }
            }
        }
        try { entries = currentSources(row, pair); }
        catch (ApiException e) {
            end(claim, row, "SOURCE_UNAVAILABLE");
            return null;
        }
        var lines = new ArrayList<ChatRiskModel.Line>();
        var gaps = new ArrayList<Gap>();
        if (row.call() != null) gaps.addAll(recordings.gaps(row.call(), row.id()));
        boolean waiting = false;
        for (var entry : entries) {
            if (!entry.voice()) {
                lines.add(new ChatRiskModel.Line(entry.id(), entry.author(), null, entry.text()));
                continue;
            }
            var transcript = requestTranscript(entry, false);
            if (transcript.waiting() && !row.partial()) waiting = true;
            else if ("READY".equals(transcript.status()) && transcript.text() != null && !transcript.text().isBlank()) {
                lines.add(new ChatRiskModel.Line(entry.id(), entry.author(), transcript.id(), transcript.text(), entry.callId() != null));
            } else if ("READY".equals(transcript.status())) {
                gaps.add(new Gap("NO_RECOGNIZED_SPEECH", false, Long.toString(entry.id()), Long.toString(entry.author()), 0, entry.duration()));
            } else if (entry.callId() != null) {
                gaps.add(new Gap(transcript.error() == null ? "TRANSCRIPT_UNAVAILABLE" : transcript.error(),
                        "FAILED".equals(transcript.status()) && !"RECORDING_DOWNLOAD_FAILED".equals(transcript.error()),
                        null, Long.toString(entry.author()), entry.startMs(), entry.startMs() + entry.duration()));
            } else gaps.add(ChatTranscripts.gap(entry, transcript));
        }
        if (waiting) {
            if (jobs.retryIfCurrent(claim, 3, "WAITING_FOR_TRANSCRIPTION")) status(row.id(), "PREPARING", null, gaps);
            return null;
        }
        if (!gaps.isEmpty() && !row.partial()) {
            if (lines.isEmpty() && gaps.stream().noneMatch(Gap::retryable)) end(claim, row, "EMPTY_SOURCE");
            else if (jobs.succeededIfCurrent(claim)) status(row.id(), "NEEDS_DECISION", null, gaps);
            return null;
        }
        if (lines.isEmpty()) {
            end(claim, row, "EMPTY_SOURCE");
            return null;
        }
        try {
            var input = ChatRiskModel.input(pair, lines, sources.usernames(pair), row.partial(), reports.context(lines));
            if (!jobs.renew(claim, 100)) return null;
            status(row.id(), "RUNNING", null, gaps);
            jdbc.sql("UPDATE ca_analysis SET attempts=attempts+1 WHERE id=?").param(row.id()).update();
            return input;
        } catch (ChatRiskModel.Failure failure) {
            end(claim, row, failure.code);
            return null;
        }
    }

    @Transactional
    void finish(DomainJobRepository.Claim claim, ChatRiskModel.Result result, ChatRiskModel.Failure failure) {
        var initial = find(Long.parseLong(claim.payloadRef()));
        var pair = sources.lock(initial.dialog(), initial.actor());
        var row = find(initial.id());
        if (!current(row, claim)) {
            jobs.succeededIfCurrent(claim);
            return;
        }
        final List<SourceRow> entries;
        try { entries = currentSources(row, pair); }
        catch (ApiException e) {
            end(claim, row, "SOURCE_UNAVAILABLE");
            return;
        }
        if (failure != null) {
            int allowed = "MODEL_OUTPUT_INVALID".equals(failure.code) ? 2 : 3;
            if (failure.retryable && row.attempts() < allowed) {
                if (jobs.retryIfCurrent(claim, 3, failure.code)) status(row.id(), "QUEUED", null, row.gaps());
            } else end(claim, row, failure.code);
            return;
        }
        if (jobs.succeededIfCurrent(claim)) {
            jdbc.sql("UPDATE ca_analysis SET expires_at=DATE_ADD(NOW(3),INTERVAL 30 DAY) WHERE id=?").param(row.id()).update();
            reports.publish(find(row.id()), pair, entries, result);
            status(row.id(), "COMPLETED", null, row.gaps());
        }
    }

    private List<SourceRow> checkedSelection(long actor, ChatService.Pair pair, Selection input) {
        sources.requireActive(pair);
        var rows = input.sourceType() == Source.CALL ? sources.callSelection(ChatService.id(input.callId()), actor) : sources.select(actor, pair, input);
        if (rows.isEmpty() && input.sourceType() != Source.CALL) throw ChatSources.invalidSelection();
        if (input.sourceType() == Source.CALL) sources.authorizeCall(pair, ChatService.id(input.callId()), actor);
        else sources.authorize(pair, earliest(rows), true, rows.stream().anyMatch(SourceRow::voice));
        return rows;
    }

    private List<SourceRow> currentSources(Row row, ChatService.Pair pair) {
        sources.requireActive(pair);
        if (!row.expiresAt().isAfter(Instant.now()) || !processing.policyVersion().equals(row.policy())) throw ApiException.notFound();
        var entries = sources.frozen(row.id(), row.actor());
        var total = sources.frozenCount(row.id());
        if (entries.isEmpty() || entries.size() != total) throw ApiException.notFound();
        if (row.call() != null) sources.authorizeCall(pair, row.call(), row.actor());
        else sources.authorize(pair, earliest(entries), true, row.voice());
        return entries;
    }

    private boolean usable(SourceRow row) {
        if (row.callId() != null) {
            var transcript = recordings.transcript(row.id());
            return "READY".equals(transcript.status()) && transcript.text() != null && !transcript.text().isBlank();
        }
        return !row.voice() || transcripts.forMessage(row.id()).map(t -> "READY".equals(t.status())
                && t.text() != null && !t.text().isBlank()).orElse(false);
    }

    private static long validate(Selection input, boolean preview) {
        if (input.sourceType() == Source.CALL && input.callId() != null && input.dialogId() == null
                && input.messageIds() == null && input.fromAt() == null && input.toAt() == null
                && (preview ? input.requestKey() == null : input.requestKey() != null)) {
            return ChatService.id(input.callId());
        }
        if (input.sourceType() != Source.MESSAGES || input.dialogId() == null || input.callId() != null
                || (preview ? input.requestKey() != null : input.requestKey() == null)) throw ChatSources.invalidSelection();
        if (input.messageIds() == null) {
            if (input.fromAt() == null || input.toAt() == null || !input.toAt().isAfter(input.fromAt())
                    || Duration.between(input.fromAt(), input.toAt()).compareTo(Duration.ofDays(30)) > 0) {
                throw ChatSources.invalidSelection();
            }
        } else if (input.fromAt() != null || input.toAt() != null) throw ChatSources.invalidSelection();
        return ChatService.id(input.dialogId());
    }

    private static String selectionKey(Selection input) {
        if (input.sourceType() == Source.CALL) return "call:" + input.callId();
        if (input.messageIds() == null) return input.fromAt().toInstant() + "/" + input.toAt().toInstant();
        return input.messageIds().stream().sorted().toList().toString();
    }

    static Instant earliest(List<SourceRow> entries) {
        return entries.stream().map(SourceRow::sentAt).min(Comparator.naturalOrder()).orElseThrow();
    }

    private void status(long id, String status, String error, List<Gap> gaps) {
        jdbc.sql("UPDATE ca_analysis SET status=?,error_code=?,gaps=? WHERE id=?")
                .params(status, error, encode(gaps), id).update();
    }

    private void end(DomainJobRepository.Claim claim, Row row, String error) {
        if (jobs.failedIfCurrent(claim, error)) status(row.id(), "FAILED", error, List.of());
    }

    private void enqueue(Row row) {
        jobs.enqueue(JOB, row.id() + ":" + row.version(), Long.toString(row.id()), Instant.now());
    }

    private static boolean current(Row row, DomainJobRepository.Claim claim) {
        return !row.terminal() && !"NEEDS_DECISION".equals(row.status())
                && (row.id() + ":" + row.version()).equals(claim.businessKey());
    }

    private Row mine(long actor, long id) {
        var row = find(id);
        if (row.actor() != actor || !row.expiresAt().isAfter(Instant.now())) throw ApiException.notFound();
        return row;
    }

    private Row find(long id) {
        return jdbc.sql("SELECT * FROM ca_analysis WHERE id=?").param(id).query(this::row)
                .optional().orElseThrow(ApiException::notFound);
    }

    private Row row(ResultSet r, int i) throws SQLException {
        return new Row(r.getLong("id"), r.getLong("requester_id"), r.getLong("dialog_id"),
                r.getString("policy_version"), r.getString("status"), r.getInt("version"), r.getInt("attempts"),
                r.getBoolean("partial"), r.getBoolean("voice"), decodeGaps(r.getString("gaps")), r.getString("error_code"),
                r.getTimestamp("created_at").toInstant(), r.getTimestamp("expires_at").toInstant(), r.getObject("call_id", Long.class));
    }

    private List<Gap> decodeGaps(String data) {
        if (data == null) return List.of();
        try { return json.readValue(data, new TypeReference<List<Gap>>() {}); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Invalid gap storage", e); }
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot store analysis gaps", e); }
    }

    private static Analysis view(Row r) {
        return new Analysis(Long.toString(r.id()), r.call() == null ? Source.MESSAGES : Source.CALL, r.status(), Integer.toString(r.version()),
                r.partial(), r.gaps(), r.error(), r.createdAt());
    }

    private static ApiException state() {
        return new ApiException(409, "INVALID_STATE", "当前分析状态无法执行此操作");
    }

    record Row(long id, long actor, long dialog, String policy, String status, int version, int attempts,
               boolean partial, boolean voice, List<Gap> gaps, String error, Instant createdAt, Instant expiresAt, Long call) {
        boolean terminal() { return List.of("FAILED", "COMPLETED", "CANCELED").contains(status); }
    }

    private ChatTranscripts.Row requestTranscript(SourceRow source, boolean retry) {
        return source.callId() == null ? transcripts.requestLocked(source, retry) : recordings.requestTranscript(source, retry);
    }

    Analysis recentCall(long actor, long call) {
        sources.callDialog(call, actor);
        var id = jdbc.sql("SELECT id FROM ca_analysis WHERE call_id=? AND requester_id=? AND expires_at>NOW(3) ORDER BY id DESC LIMIT 1")
                .params(call, actor).query(Long.class).optional();
        return id.map(value -> get(actor, value)).orElse(null);
    }

    private String callsRecordingStatus(long call) {
        return jdbc.sql("SELECT status FROM im_call_recording WHERE call_id=?").param(call).query(String.class).single();
    }
}
