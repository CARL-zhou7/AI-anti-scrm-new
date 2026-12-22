package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatService.id;

import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.common.error.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class ChatSources {
    static final String MESSAGE_FIELDS = "m.id,m.dialog_id,m.author_id,m.kind,m.text,m.duration_ms,m.sent_at";
    static final String VISIBLE = """
            NOT EXISTS (SELECT 1 FROM im_message_hidden h WHERE h.message_id=m.id AND h.user_id=:actor)
            """;
    private final JdbcClient jdbc;
    private final ChatService chat;
    private final ChatProcessingConfig processing;
    private final UserRepository users;

    ChatSources(JdbcClient jdbc, ChatService chat, ChatProcessingConfig processing, UserRepository users) {
        this.jdbc = jdbc;
        this.chat = chat;
        this.processing = processing;
        this.users = users;
    }

    ChatService.Pair lock(long dialogId, long actor) {
        var dialog = chat.lockDialog(dialogId, actor);
        users.lockById(dialog.low()).orElseThrow(ApiException::notFound);
        users.lockById(dialog.high()).orElseThrow(ApiException::notFound);
        return dialog;
    }

    void requireActive(ChatService.Pair dialog) {
        if (!"ACTIVE".equals(dialog.status())) throw new ApiException(403, "NOT_FRIENDS", "只有当前好友可处理聊天来源");
    }

    SourceRow message(long messageId, long actor) {
        return jdbc.sql("SELECT " + MESSAGE_FIELDS + """
                 FROM im_message m JOIN im_dialog_member dm ON dm.dialog_id=m.dialog_id
                 WHERE m.id=:message AND dm.user_id=:actor AND m.kind IN ('TEXT','VOICE') AND
                """ + VISIBLE).param("message", messageId).param("actor", actor)
                .query(ChatSources::row).optional().orElseThrow(ApiException::notFound);
    }

    List<SourceRow> select(long actor, ChatService.Pair dialog, ChatAnalysisModels.Selection input) {
        if (input.messageIds() != null) {
            var ids = input.messageIds().stream().map(ChatService::id).toList();
            if (ids.isEmpty() || ids.size() > 200 || Set.copyOf(ids).size() != ids.size()) throw invalidSelection();
            var rows = byIds(actor, dialog, ids);
            if (rows.size() != ids.size()) throw ApiException.notFound();
            return rows;
        }
        var rows = jdbc.sql("SELECT " + MESSAGE_FIELDS + """
                 FROM im_message m WHERE m.dialog_id=:dialog AND m.seq<=:last
                   AND m.sent_at>=:start AND m.sent_at<:end AND m.kind IN ('TEXT','VOICE') AND
                """ + VISIBLE + " ORDER BY m.seq LIMIT 201")
                .param("dialog", dialog.id()).param("last", dialog.lastSeq()).param("actor", actor)
                .param("start", input.fromAt().toInstant()).param("end", input.toAt().toInstant())
                .query(ChatSources::row).list();
        if (rows.size() > 200) throw invalidSelection();
        return rows;
    }

    List<SourceRow> frozen(long analysis, long actor) {
        Long call = jdbc.sql("SELECT call_id FROM ca_analysis WHERE id=?").param(analysis)
                .query((r, i) -> r.getObject(1, Long.class)).list().getFirst();
        if (call != null) {
            callDialog(call, actor);
            return jdbc.sql("""
                    SELECT s.*,c.dialog_id,c.connected_at FROM ca_call_input i JOIN im_call_slice s ON s.id=i.slice_id
                    JOIN im_call c ON c.id=s.call_id WHERE i.analysis_id=? ORDER BY s.start_ms,s.speaker_id,s.id
                    """).param(analysis).query(ChatSources::callRow).list();
        }
        return jdbc.sql("SELECT " + MESSAGE_FIELDS + """
                 FROM ca_input i JOIN im_message m ON m.id=i.message_id
                 WHERE i.analysis_id=:analysis AND m.kind IN ('TEXT','VOICE') AND
                """ + VISIBLE + " ORDER BY m.seq").param("analysis", analysis).param("actor", actor)
                .query(ChatSources::row).list();
    }

    long callDialog(long call, long actor) {
        return jdbc.sql("""
                SELECT c.dialog_id FROM im_call c WHERE c.id=:call AND :actor IN (c.caller_id,c.callee_id)
                AND NOT EXISTS (SELECT 1 FROM im_message m JOIN im_message_hidden h ON h.message_id=m.id
                    WHERE m.call_id=c.id AND h.user_id=:actor)
                """).param("call", call).param("actor", actor).query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    List<SourceRow> callSelection(long call, long actor) {
        callDialog(call, actor);
        return jdbc.sql("SELECT s.*,c.dialog_id,c.connected_at FROM im_call_slice s JOIN im_call c ON c.id=s.call_id WHERE s.call_id=? ORDER BY s.start_ms,s.speaker_id,s.id")
                .param(call).query(ChatSources::callRow).list();
    }

    SourceRow slice(long id, long actor) {
        var row = jdbc.sql("SELECT s.*,c.dialog_id,c.connected_at FROM im_call_slice s JOIN im_call c ON c.id=s.call_id WHERE s.id=?")
                .param(id).query(ChatSources::callRow).optional().orElseThrow(ApiException::notFound);
        callDialog(row.callId(), actor);
        return row;
    }

    void authorizeCall(ChatService.Pair pair, long call, long actor) {
        requireActive(pair);
        if (callDialog(call, actor) != pair.id()) throw ApiException.notFound();
        if (processing.model() == null || processing.asr() == null) {
            throw new ApiException(503, "SERVICE_UNAVAILABLE", "当前环境尚未启用通话转写和风险分析，请先配置处理服务");
        }
        var recording = jdbc.sql("""
                SELECT COALESCE(r.started_at,r.requested_at),r.policy_version FROM im_call_recording r JOIN im_call c ON c.id=r.call_id
                WHERE r.call_id=? AND r.expires_at>NOW(3) AND c.media_revoked=FALSE AND c.ended_at IS NOT NULL
                  AND r.status IN ('FINALIZING','READY','PARTIAL')
                  AND (SELECT COUNT(*) FROM im_call_member m WHERE m.call_id=c.id AND m.recording_agreed=TRUE)=2
                """).param(call).query((r, i) -> Map.entry(r.getTimestamp(1).toInstant(), r.getString(2)))
                .optional().orElseThrow(() -> new ApiException(409, "SOURCE_UNAVAILABLE", "通话录音尚在整理或已不可用"));
        if (!processing.policyVersion().equals(recording.getValue())) throw ApiException.notFound();
        authorize(pair, recording.getKey(), true, true);
    }

    int frozenCount(long analysis) {
        return jdbc.sql("SELECT (SELECT COUNT(*) FROM ca_input WHERE analysis_id=?) + (SELECT COUNT(*) FROM ca_call_input WHERE analysis_id=?)")
                .params(analysis, analysis).query(Integer.class).single();
    }

    int excludedCalls(long actor, ChatService.Pair dialog, ChatAnalysisModels.Selection selection) {
        if (selection.messageIds() != null) return 0;
        return jdbc.sql("""
                SELECT COUNT(*) FROM im_message m WHERE m.dialog_id=:dialog AND m.seq<=:last AND m.kind='CALL'
                AND m.sent_at>=:start AND m.sent_at<:end AND
                """ + VISIBLE).param("dialog", dialog.id()).param("last", dialog.lastSeq()).param("actor", actor)
                .param("start", selection.fromAt().toInstant()).param("end", selection.toAt().toInstant())
                .query(Integer.class).single();
    }

    private List<SourceRow> byIds(long actor, ChatService.Pair dialog, List<Long> ids) {
        return jdbc.sql("SELECT " + MESSAGE_FIELDS + """
                 FROM im_message m WHERE m.dialog_id=:dialog AND m.seq<=:last
                 AND m.id IN (:ids) AND m.kind IN ('TEXT','VOICE') AND
                """ + VISIBLE + " ORDER BY m.seq").param("dialog", dialog.id()).param("last", dialog.lastSeq())
                .param("ids", ids).param("actor", actor).query(ChatSources::row).list();
    }

    void authorize(ChatService.Pair dialog, Instant earliest, boolean analysis, boolean voice) {
        if (analysis && (processing.model() == null || !granted(dialog, earliest, "analysis"))
                || voice && (processing.asr() == null || !granted(dialog, earliest, "transcription"))) {
            throw new ApiException(403, "CONSENT_REQUIRED", "该来源缺少双方有效授权");
        }
    }

    private boolean granted(ChatService.Pair dialog, Instant earliest, String purpose) {
        return earliest.isAfter(grantStart(dialog.low(), purpose)) && earliest.isAfter(grantStart(dialog.high(), purpose));
    }

    private Instant grantStart(long actor, String purpose) {
        var policy = processing.policyVersion();
        return jdbc.sql("""
                SELECT granted_at FROM im_consent WHERE user_id=:actor AND policy_version=:policy AND %1$s=TRUE
                AND version>COALESCE((SELECT MAX(version) FROM im_consent
                    WHERE user_id=:actor AND (policy_version<>:policy OR %1$s=FALSE)),0)
                ORDER BY version LIMIT 1
                """.formatted(purpose)).param("actor", actor).param("policy", policy)
                .query((r, i) -> r.getTimestamp(1).toInstant()).optional().orElse(Instant.MAX);
    }

    List<String> usernames(ChatService.Pair dialog) {
        return jdbc.sql("SELECT username FROM sys_user WHERE id IN (?,?)").params(dialog.low(), dialog.high())
                .query(String.class).list();
    }

    static ApiException invalidSelection() {
        return ApiException.field("selection", "VALUE_INVALID", "请选择同一会话的 1—200 条消息或指定有效时段");
    }

    private static SourceRow row(ResultSet r, int index) throws SQLException {
        return new SourceRow(r.getLong("id"), r.getLong("dialog_id"), r.getLong("author_id"),
                r.getString("kind"), r.getString("text"), r.getObject("duration_ms", Integer.class),
                r.getTimestamp("sent_at").toInstant());
    }

    private static SourceRow callRow(ResultSet r, int index) throws SQLException {
        int start = r.getInt("start_ms");
        return new SourceRow(r.getLong("id"), r.getLong("dialog_id"), r.getLong("speaker_id"), "CALL", r.getString("text"),
                r.getInt("duration_ms"), r.getTimestamp("connected_at").toInstant().plusMillis(start), r.getLong("call_id"), start);
    }

    record SourceRow(long id, long dialog, long author, String kind, String text, Integer duration, Instant sentAt,
                     Long callId, Integer startMs) {
        SourceRow(long id, long dialog, long author, String kind, String text, Integer duration, Instant sentAt) {
            this(id, dialog, author, kind, text, duration, sentAt, null, null);
        }
        boolean voice() { return "VOICE".equals(kind) || callId != null; }
    }
}
