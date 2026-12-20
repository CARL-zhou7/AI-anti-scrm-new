package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatCallModels.*;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ChatRecordings {
    static final String IMPORT = "IM_CALL_IMPORT";
    static final String TRANSCRIBE = "IM_CALL_TRANSCRIBE";
    private final JdbcClient jdbc;
    private final ChatCalls calls;
    private final ChatService chat;
    private final ChatSources sources;
    private final ChatRecordingStore store;
    private final ChatProcessingConfig processing;
    private final DomainJobRepository jobs;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;
    private final String callbackKey;

    ChatRecordings(JdbcClient jdbc, ChatCalls calls, ChatService chat, ChatSources sources, ChatRecordingStore store,
                   ChatProcessingConfig processing, DomainJobRepository jobs, ApplicationEventPublisher events,
                   ObjectMapper json, @Value("${app.chat.recording-callback-key:}") String callbackKey) {
        this.jdbc = jdbc; this.calls = calls; this.chat = chat; this.sources = sources; this.store = store;
        this.processing = processing; this.jobs = jobs; this.events = events; this.json = json; this.callbackKey = callbackKey;
        if (store.enabled() && callbackKey.length() < 16) {
            throw new IllegalArgumentException("Call recording requires the RTC callback signing key (16+ characters)");
        }
    }

    @Transactional
    Call choose(long actor, byte[] session, long callId, RecordingChoice choice) {
        var initial = calls.get(actor, callId);
        sources.requireActive(sources.lock(ChatService.id(initial.dialogId()), actor));
        var call = calls.recordingDevice(actor, session, callId, choice.deviceKey());
        if (!store.enabled()) throw new ApiException(503, "SERVICE_UNAVAILABLE", "当前环境尚未配置通话录音");
        var receipt = chat.receipt(actor, "CALL_RECORDING_CONSENT", callId, choice.requestKey(),
                choice.expectedVersion() + "|" + choice.agreed());
        if (receipt.resourceId().isPresent()) return call;
        if (!call.version().equals(choice.expectedVersion())) {
            throw new ApiException(409, "VERSION_CONFLICT", "通话状态已更新，请重试");
        }
        if (!List.of("OFF", "PENDING").contains(call.recordingStatus())) {
            throw new ApiException(409, "INVALID_STATE", "本次录音已启动或结束");
        }
        jdbc.sql("UPDATE im_call_member SET recording_agreed=? WHERE call_id=? AND user_id=?")
                .params(choice.agreed(), callId, actor).update();
        jdbc.sql("""
                INSERT IGNORE INTO im_call_recording(call_id,task_id,policy_version,expires_at)
                VALUES (?,?,?,DATE_ADD(NOW(3),INTERVAL 7 DAY))
                """).params(callId, UUID.randomUUID().toString().replace("-", ""), processing.policyVersion()).update();
        int agreed = jdbc.sql("SELECT COUNT(*) FROM im_call_member WHERE call_id=? AND recording_agreed=TRUE")
                .param(callId).query(Integer.class).single();
        jdbc.sql("UPDATE im_call_recording SET status=?,requested_at=NOW(3) WHERE call_id=?")
                .params(agreed == 2 ? "STARTING" : agreed == 1 ? "PENDING" : "OFF", callId).update();
        changed(callId);
        chat.saveReceipt(receipt, callId);
        return calls.get(actor, callId);
    }

    Recording get(long actor, long callId) {
        var call = calls.get(actor, callId);
        requireReadable(callId);
        boolean textVisible;
        try {
            var task = readTask(callId);
            sources.authorize(chat.memberDialog(task.dialog(), actor), task.start() == null ? task.requested() : task.start(), false, true);
            textVisible = true;
        } catch (ApiException error) { textVisible = false; }
        final boolean includeText = textVisible;
        var slices = jdbc.sql("""
                SELECT id,speaker_id,start_ms,duration_ms,text,status FROM im_call_slice
                WHERE call_id=? AND audio IS NOT NULL ORDER BY start_ms,speaker_id,id
                """).param(callId).query((r, i) -> new RecordingSlice(Long.toString(r.getLong("id")),
                        Long.toString(r.getLong("speaker_id")), r.getInt("start_ms"),
                        r.getInt("start_ms") + r.getInt("duration_ms"), includeText ? r.getString("text") : null, r.getString("status"))).list();
        return new Recording(Long.toString(callId), call.recordingStatus(), slices, gaps(callId));
    }

    byte[] audio(long actor, long callId, long slice, boolean mixed) {
        calls.get(actor, callId);
        requireReadable(callId);
        if (mixed) {
            var source = sources.slice(slice, actor);
            if (source.callId() != callId) throw ApiException.notFound();
            var clips = jdbc.sql("""
                    SELECT start_ms,audio FROM im_call_slice WHERE call_id=? AND audio IS NOT NULL
                    AND start_ms<? AND start_ms+duration_ms>?
                    """).params(callId, source.startMs() + source.duration(), source.startMs())
                    .query((r, i) -> new ChatAudio.Clip(r.getInt(1), r.getBytes(2))).list();
            return ChatAudio.mix(clips, source.startMs(), source.duration());
        }
        return jdbc.sql("SELECT audio FROM im_call_slice WHERE id=? AND call_id=? AND audio IS NOT NULL")
                .params(slice, callId).query(byte[].class).optional().orElseThrow(ApiException::notFound);
    }

    private void requireReadable(long callId) {
        if (jdbc.sql("""
                SELECT COUNT(*) FROM im_call_recording r JOIN im_call c ON c.id=r.call_id
                WHERE r.call_id=? AND r.expires_at>NOW(3) AND c.media_revoked=FALSE
                AND (SELECT COUNT(*) FROM im_call_member m WHERE m.call_id=c.id AND m.recording_agreed=TRUE)=2
                """).param(callId).query(Integer.class).single() != 1) throw ApiException.notFound();
    }

    List<Long> pending() {
        return jdbc.sql("SELECT call_id FROM im_call_recording WHERE status IN ('STARTING','RECORDING','FINALIZING')")
                .query(Long.class).list();
    }

    @Transactional
    Task task(long id) {
        var task = readTask(id);
        sources.lock(task.dialog(), task.caller());
        boolean ended = jdbc.sql("SELECT ended_at IS NOT NULL OR media_revoked=TRUE FROM im_call WHERE id=?")
                .param(id).query(Boolean.class).single();
        if ((ended || !store.enabled() || !task.expires().isAfter(Instant.now())) && task.stop() == null) {
            jdbc.sql("UPDATE im_call_recording SET status='FINALIZING',stopped_at=NOW(3) WHERE call_id=?")
                    .param(id).update();
            changed(id);
            task = readTask(id);
        }
        return task;
    }

    @Transactional
    void started(Task task, Instant actualStart) {
        sources.lock(task.dialog(), task.caller());
        // A late start acknowledgement may never undo a user stop or a hangup.
        jdbc.sql("""
                UPDATE im_call_recording SET started_at=COALESCE(started_at,?),
                  status=IF(stopped_at IS NULL,'RECORDING','FINALIZING')
                WHERE call_id=? AND status IN ('STARTING','FINALIZING')
                """).params(actualStart, task.call()).update();
        changed(task.call());
    }

    @Transactional
    void stopped(Task task) {
        sources.lock(task.dialog(), task.caller());
        jdbc.sql("""
                UPDATE im_call_recording SET stop_confirmed=TRUE,finalized_at=COALESCE(finalized_at,NOW(3))
                WHERE call_id=? AND stopped_at IS NOT NULL
                """).param(task.call()).update();
    }

    @Transactional
    void settle(Task task) {
        sources.lock(task.dialog(), task.caller());
        var current = readTask(task.call());
        if (current.stop() == null || !current.confirmed() || current.finalized() == null
                || current.finalized().plusSeconds(60).isAfter(Instant.now())) return;
        int pending = jdbc.sql("SELECT COUNT(*) FROM im_call_slice WHERE call_id=? AND status='PENDING'")
                .param(task.call()).query(Integer.class).single();
        if (pending != 0) return;
        int count = jdbc.sql("SELECT COUNT(*) FROM im_call_slice WHERE call_id=? AND audio IS NOT NULL")
                .param(task.call()).query(Integer.class).single();
        jdbc.sql("UPDATE im_call_recording SET status=? WHERE call_id=? AND status='FINALIZING'")
                .params(count == 0 ? "FAILED" : gaps(task.call()).isEmpty() ? "READY" : "PARTIAL", task.call()).update();
        changed(task.call());
    }

    @Transactional
    void failedStart(Task task) {
        if (task.requested().plusSeconds(60).isAfter(Instant.now())) return;
        sources.lock(task.dialog(), task.caller());
        jdbc.sql("""
                UPDATE im_call_recording SET status='FINALIZING',stopped_at=COALESCE(stopped_at,NOW(3)),error_code='RECORDING_UNAVAILABLE'
                WHERE call_id=? AND status='STARTING'
                """).param(task.call()).update();
        changed(task.call());
    }

    @Transactional
    void callback(JsonNode event) {
        verify(event, callbackKey);
        if (!store.enabled() || !"SegmentRealTimeData".equals(event.path("EventType").asText())
                || !"2023-11-01".equals(event.path("Version").asText())) throw invalidCallback();
        final JsonNode data;
        try { data = json.readTree(event.path("EventData").asText()); }
        catch (Exception e) { throw invalidCallback(); }
        String taskId = data.path("TaskId").asText();
        var ids = jdbc.sql("SELECT call_id FROM im_call_recording WHERE task_id=?").param(taskId).query(Long.class).list();
        if (ids.isEmpty()) throw invalidCallback();
        long id = ids.getFirst();
        var task = task(id);
        if (!task.app().equals(event.path("AppId").asText()) || !task.app().equals(data.path("AppId").asText())
                || !task.room().equals(data.path("RoomId").asText()) || !store.matches(data.path("Bucket").asText())) {
            throw invalidCallback();
        }
        if (jdbc.sql("INSERT IGNORE INTO im_rtc_callback(event_id) VALUES (?)")
                .param(event.path("EventId").asText()).update() == 0) return;
        if (!task.expires().isAfter(Instant.now()) || task.start() == null && task.stop() != null) return;
        if (jdbc.sql("SELECT COUNT(*) FROM im_call_member WHERE call_id=? AND recording_agreed=TRUE")
                .param(id).query(Integer.class).single() != 2) throw invalidCallback();
        var items = data.path("Data");
        if (!items.isArray() || items.size() > 64) throw invalidCallback();
        for (var item : items) {
            var stream = item.path("Stream");
            String uid = stream.path("UserId").asText();
            if (stream.path("StreamType").asInt(-1) != 0 || !task.uids().contains(uid)) throw invalidCallback();
            String key = item.path("ObjectKey").asText();
            // Use the vendor's media start in the configured filename. TimeStamp is file creation, not speech time.
            var match = Pattern.compile(Pattern.quote(taskId + "_" + uid + "_") + "([0-9]{13})_[0-9]+(?:_[A-Za-z0-9]+)?\\.wav").matcher(key);
            if (!match.matches()) throw invalidCallback();
            long mediaStart = Long.parseLong(match.group(1));
            int duration = item.path("Duration").asInt();
            if (duration < 1 || duration > 60000) throw invalidCallback();
            long from = Math.max(mediaStart, task.requested().toEpochMilli());
            long to = Math.min(mediaStart + duration, task.stop() == null ? Long.MAX_VALUE : task.stop().toEpochMilli());
            if (from >= to) continue;
            int offset = Math.toIntExact(from - task.connected().toEpochMilli());
            long speaker = jdbc.sql("SELECT user_id FROM im_call_member WHERE call_id=? AND rtc_uid=?")
                    .params(id, uid).query(Long.class).single();
            int inserted = jdbc.sql("""
                    INSERT IGNORE INTO im_call_slice(call_id,speaker_id,object_key,start_ms,duration_ms,trim_start_ms)
                    VALUES (?,?,?,?,?,?)
                    """).params(id, speaker, key, offset, Math.toIntExact(to - from), Math.toIntExact(from - mediaStart)).update();
            if (inserted != 0) {
                long slice = jdbc.sql("SELECT id FROM im_call_slice WHERE call_id=? AND speaker_id=? AND start_ms=?")
                        .params(id, speaker, offset).query(Long.class).single();
                jobs.enqueue(IMPORT, Long.toString(slice), Long.toString(slice), Instant.now());
            }
        }
    }

    static void verify(JsonNode event, String secret) {
        var values = new ArrayList<String>();
        for (var field : List.of("EventType", "EventData", "EventTime", "EventId", "AppId", "Version", "Nonce")) {
            String value = event.path(field).asText();
            if (value.isBlank()) throw invalidCallback();
            values.add(value);
        }
        if (secret.isBlank() || event.path("EventId").asText().length() > 128) throw invalidCallback();
        try {
            if (Math.abs(java.time.Duration.between(Instant.parse(event.path("EventTime").asText()), Instant.now()).toSeconds()) > 86400) {
                throw invalidCallback();
            }
        } catch (java.time.format.DateTimeParseException e) { throw invalidCallback(); }
        values.add(secret);
        values.sort(String::compareTo);
        byte[] expected = ChatService.hash(String.join("", values));
        byte[] actual;
        try { actual = HexFormat.of().parseHex(event.path("Signature").asText()); }
        catch (IllegalArgumentException e) { throw invalidCallback(); }
        if (!MessageDigest.isEqual(expected, actual)) throw invalidCallback();
    }

    @Transactional
    Import prepareImport(DomainJobRepository.Claim claim) {
        var row = slice(Long.parseLong(claim.payloadRef()));
        if (!"PENDING".equals(row.status())) { jobs.succeededIfCurrent(claim); return null; }
        try { requireReadable(row.call()); }
        catch (ApiException error) {
            jobs.failedIfCurrent(claim, "SOURCE_UNAVAILABLE");
            jdbc.sql("UPDATE im_call_slice SET status='EXPIRED',audio=NULL,text=NULL WHERE id=?").param(row.id()).update();
            return null;
        }
        if (!jobs.renew(claim, 100)) return null;
        return new Import(row.id(), row.call(), row.key(), row.trim(), row.duration());
    }

    @Transactional
    void imported(DomainJobRepository.Claim claim, byte[] audio, String error) {
        var row = slice(Long.parseLong(claim.payloadRef()));
        var task = readTask(row.call());
        sources.lock(task.dialog(), task.caller());
        if (!"PENDING".equals(row.status())) { jobs.succeededIfCurrent(claim); return; }
        try { requireReadable(row.call()); }
        catch (ApiException unavailable) { audio = null; error = "SOURCE_UNAVAILABLE"; }
        if (error != null && !"SOURCE_UNAVAILABLE".equals(error) && claim.attempts() < 3) { jobs.retryIfCurrent(claim, 3, error); return; }
        if (!(error == null ? jobs.succeededIfCurrent(claim) : jobs.failedIfCurrent(claim, error))) return;
        jdbc.sql("UPDATE im_call_slice SET audio=?,status=?,error_code=? WHERE id=?")
                .params(audio, error == null ? "AVAILABLE" : "FAILED", error, row.id()).update();
        changed(row.call());
    }

    ChatTranscripts.Row transcript(long id) {
        var row = slice(id);
        return new ChatTranscripts.Row(row.id(), row.id(), row.generation(), row.status(), row.text(), row.error(), false);
    }

    ChatTranscripts.Row requestTranscript(ChatSources.SourceRow source, boolean retry) {
        var row = slice(source.id());
        if (row.audio() && ("AVAILABLE".equals(row.status()) || retry && "FAILED".equals(row.status()))) {
            jdbc.sql("UPDATE im_call_slice SET status='QUEUED',error_code=NULL,generation=generation+1 WHERE id=?")
                    .param(row.id()).update();
            jobs.enqueue(TRANSCRIBE, row.id() + ":" + (row.generation() + 1), Long.toString(row.id()), Instant.now());
        }
        return transcript(row.id());
    }

    @Transactional
    byte[] prepareTranscript(DomainJobRepository.Claim claim) {
        var row = slice(Long.parseLong(claim.payloadRef()));
        var task = readTask(row.call());
        var pair = sources.lock(task.dialog(), task.caller());
        if (!current(row, claim)) { jobs.succeededIfCurrent(claim); return null; }
        try { sources.authorizeCall(pair, task.call(), task.caller()); }
        catch (ApiException e) { finishTranscript(claim, null, false, "SOURCE_UNAVAILABLE"); return null; }
        if (!jobs.renew(claim, 100)) return null;
        jdbc.sql("UPDATE im_call_slice SET status='RUNNING' WHERE id=?").param(row.id()).update();
        return jdbc.sql("SELECT audio FROM im_call_slice WHERE id=?").param(row.id()).query(byte[].class).single();
    }

    @Transactional
    void finishTranscript(DomainJobRepository.Claim claim, String text, boolean retry, String error) {
        var row = slice(Long.parseLong(claim.payloadRef()));
        var task = readTask(row.call());
        var pair = sources.lock(task.dialog(), task.caller());
        if (!current(row, claim)) { jobs.succeededIfCurrent(claim); return; }
        try { sources.authorizeCall(pair, task.call(), task.caller()); }
        catch (ApiException e) { text = null; retry = false; error = "SOURCE_UNAVAILABLE"; }
        String status;
        if (error == null) { if (!jobs.succeededIfCurrent(claim)) return; status = "READY"; }
        else if (retry && claim.attempts() < 3) { if (!jobs.retryIfCurrent(claim, 3, error)) return; status = "QUEUED"; }
        else { if (!jobs.failedIfCurrent(claim, error)) return; status = "FAILED"; }
        jdbc.sql("UPDATE im_call_slice SET status=?,text=?,error_code=? WHERE id=?").params(status, text, error, row.id()).update();
        changed(row.call());
    }

    List<ChatAnalysisModels.Gap> gaps(long call) {
        return gaps(call, null);
    }

    List<ChatAnalysisModels.Gap> gaps(long call, Long analysis) {
        var gaps = new ArrayList<ChatAnalysisModels.Gap>();
        int end = jdbc.sql("SELECT TIMESTAMPDIFF(MICROSECOND,connected_at,COALESCE(ended_at,NOW(3))) DIV 1000 FROM im_call WHERE id=?")
                .param(call).query(Integer.class).single();
        for (long speaker : jdbc.sql("SELECT user_id FROM im_call_member WHERE call_id=?").param(call).query(Long.class).list()) {
            int cursor = 0;
            var query = jdbc.sql("SELECT s.start_ms,s.duration_ms FROM im_call_slice s WHERE s.call_id=:call AND s.speaker_id=:speaker AND s.audio IS NOT NULL"
                    + (analysis == null ? "" : " AND EXISTS (SELECT 1 FROM ca_call_input i WHERE i.slice_id=s.id AND i.analysis_id=:analysis)")
                    + " ORDER BY s.start_ms").param("call", call).param("speaker", speaker);
            if (analysis != null) query.param("analysis", analysis);
            var spans = query.query((r, i) -> new int[] { r.getInt(1), r.getInt(2) }).list();
            for (var span : spans) {
                if (span[0] > cursor + 500) gaps.add(gap(speaker, cursor, span[0]));
                cursor = Math.max(cursor, span[0] + span[1]);
            }
            if (cursor + 500 < end) gaps.add(gap(speaker, cursor, end));
        }
        return gaps;
    }

    private static ChatAnalysisModels.Gap gap(long speaker, int start, int end) {
        return new ChatAnalysisModels.Gap("RECORDING_GAP", false, null, Long.toString(speaker), start, end);
    }

    @Transactional
    void cleanUp() {
        jdbc.sql("""
                UPDATE im_call_slice s JOIN im_call_recording r ON r.call_id=s.call_id JOIN im_call c ON c.id=r.call_id
                SET s.audio=NULL,s.text=NULL,s.status='EXPIRED' WHERE r.expires_at<=NOW(3) OR c.media_revoked=TRUE
                """).update();
        jdbc.sql("UPDATE im_call_recording SET status='EXPIRED' WHERE expires_at<=NOW(3) AND stop_confirmed=TRUE").update();
        jdbc.sql("""
                UPDATE im_call_slice s JOIN im_call_recording r ON r.call_id=s.call_id JOIN im_call c ON c.id=r.call_id
                SET s.text=NULL,s.status='AVAILABLE',s.generation=s.generation+1,s.error_code=NULL
                WHERE s.audio IS NOT NULL AND s.text IS NOT NULL AND (r.policy_version<>? OR
                  (SELECT COUNT(DISTINCT g.user_id) FROM im_consent g
                    WHERE g.user_id IN (c.caller_id,c.callee_id) AND g.policy_version=r.policy_version
                      AND g.transcription=TRUE AND g.granted_at<COALESCE(r.started_at,r.requested_at)
                      AND NOT EXISTS (SELECT 1 FROM im_consent later WHERE later.user_id=g.user_id AND later.version>g.version
                        AND (later.transcription=FALSE OR later.policy_version<>g.policy_version)))<>2)
                """).param(processing.policyVersion()).update();
        jdbc.sql("""
                DELETE a FROM ca_analysis a JOIN im_call_recording r ON r.call_id=a.call_id JOIN im_call c ON c.id=a.call_id
                WHERE r.expires_at<=NOW(3) OR c.media_revoked=TRUE OR a.policy_version<>?
                """).param(processing.policyVersion()).update();
        for (String table : List.of("im_notice", "ca_report")) {
            jdbc.sql("DELETE t FROM " + table + """
                     t JOIN ca_analysis a ON a.id=t.analysis_id JOIN im_message m ON m.call_id=a.call_id
                    JOIN im_message_hidden h ON h.message_id=m.id AND h.user_id=t.recipient_id
                    """).update();
        }
        jdbc.sql("DELETE FROM im_rtc_callback WHERE received_at<DATE_SUB(NOW(3),INTERVAL 2 DAY)").update();
    }

    private Task readTask(long call) {
        return jdbc.sql("SELECT r.*,c.dialog_id,c.caller_id,c.room_key,c.rtc_app_id,c.connected_at FROM im_call_recording r JOIN im_call c ON c.id=r.call_id WHERE r.call_id=?")
                .param(call).query((r, i) -> new Task(call, r.getLong("dialog_id"), r.getLong("caller_id"),
                        r.getString("room_key"), r.getString("rtc_app_id"), r.getString("task_id"), r.getString("status"),
                        instant(r, "requested_at"), instant(r, "started_at"), instant(r, "stopped_at"), instant(r, "finalized_at"),
                        instant(r, "connected_at"), instant(r, "expires_at"), r.getBoolean("stop_confirmed"),
                        jdbc.sql("SELECT rtc_uid FROM im_call_member WHERE call_id=? ORDER BY user_id").param(call).query(String.class).list()))
                .optional().orElseThrow(ApiException::notFound);
    }

    private Slice slice(long id) {
        return jdbc.sql("SELECT *,audio IS NOT NULL AS has_audio FROM im_call_slice WHERE id=?").param(id).query((r, i) ->
                new Slice(id, r.getLong("call_id"), r.getString("object_key"), r.getInt("trim_start_ms"), r.getInt("duration_ms"),
                        r.getString("status"), r.getString("text"), r.getInt("generation"), r.getString("error_code"), r.getBoolean("has_audio")))
                .optional().orElseThrow(ApiException::notFound);
    }

    private void changed(long call) {
        jdbc.sql("UPDATE im_call SET version=version+1 WHERE id=?").param(call).update();
        for (long actor : jdbc.sql("SELECT user_id FROM im_call_member WHERE call_id=?").param(call).query(Long.class).list()) {
            events.publishEvent(new ChatService.Push(actor, Map.of("type", "call.changed", "callId", Long.toString(call))));
        }
    }

    private static boolean current(Slice row, DomainJobRepository.Claim claim) {
        return (row.id() + ":" + row.generation()).equals(claim.businessKey()) && List.of("QUEUED", "RUNNING").contains(row.status());
    }
    private static Instant instant(java.sql.ResultSet r, String key) throws java.sql.SQLException {
        var value = r.getTimestamp(key); return value == null ? null : value.toInstant();
    }
    private static ApiException invalidCallback() { return new ApiException(403, "FORBIDDEN", "无效的录音回调"); }
    record Task(long call, long dialog, long caller, String room, String app, String task, String status,
                Instant requested, Instant start, Instant stop, Instant finalized, Instant connected, Instant expires,
                boolean confirmed, List<String> uids) {}
    record Import(long id, long call, String key, int trim, int duration) {}
    private record Slice(long id, long call, String key, int trim, int duration, String status, String text,
                         int generation, String error, boolean audio) {}
}
