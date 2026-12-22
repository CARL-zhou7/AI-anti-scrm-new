package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatCallModels.*;
import static com.aiscam.antiscam.chat.ChatService.id;

import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.auth.service.LoginSessions;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ChatCalls {
    private static final String SELECT = """
            SELECT c.*,u.username AS caller_name,v.username AS callee_name FROM im_call c
            JOIN sys_user u ON u.id=c.caller_id JOIN sys_user v ON v.id=c.callee_id
            """;
    private static final String VISIBLE = """
            NOT EXISTS (SELECT 1 FROM im_message m JOIN im_message_hidden h ON h.message_id=m.id
                        WHERE m.call_id=c.id AND h.user_id=:actor)
            """;
    private static final int RING_SECONDS = 30;
    private static final int CONNECT_SECONDS = 20;
    private static final int DISCONNECT_SECONDS = 15;
    private static final int OBSERVATION_SECONDS = 45;
    static final int TOKEN_SECONDS = 90;

    private final ChatService chat;
    private final ChatSources sources;
    private final ChatRtcProvider rtc;
    private final LoginSessions sessions;
    private final UserRepository users;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final ChatRecordingStore recordingStore;
    private final SignedCursor cursors = new SignedCursor();

    ChatCalls(ChatService chat, ChatSources sources, ChatRtcProvider rtc, LoginSessions sessions, UserRepository users,
              JdbcClient jdbc, ApplicationEventPublisher events, Clock clock, ChatRecordingStore recordingStore) {
        this.chat = chat;
        this.sources = sources;
        this.rtc = rtc;
        this.sessions = sessions;
        this.users = users;
        this.jdbc = jdbc;
        this.events = events;
        this.clock = clock;
        this.recordingStore = recordingStore;
    }

    Disclosure disclosure(long actor) {
        return new Disclosure(rtc.disclosureVersion(), rtc.enabled() && acknowledged(actor));
    }

    @Transactional
    Disclosure updateDisclosure(long actor, DisclosureWrite disclosure) {
        requireAvailable();
        users.lockById(actor).orElseThrow(ApiException::notFound);
        if (!rtc.disclosureVersion().equals(disclosure.version())) {
            throw new ApiException(409, "VERSION_CONFLICT", "通话说明已更新，请重新读取");
        }
        if (disclosure.acknowledged()) {
            jdbc.sql("""
                    INSERT INTO im_rtc_disclosure (user_id,policy_version,acknowledged_at) VALUES (?,?,?)
                    ON DUPLICATE KEY UPDATE policy_version=VALUES(policy_version),acknowledged_at=VALUES(acknowledged_at)
                    """).params(actor, disclosure.version(), now()).update();
        } else {
            jdbc.sql("DELETE FROM im_rtc_disclosure WHERE user_id=?").param(actor).update();
            jdbc.sql("""
                    UPDATE im_call c JOIN im_call_member m ON m.call_id=c.id
                    SET c.media_revoked=TRUE WHERE m.occupied_user_id=?
                    """).param(actor).update();
        }
        return disclosure(actor);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Call dial(long actor, byte[] session, Dial body) {
        requireAvailable();
        long dialogId = id(body.dialogId());
        String device = device(body.deviceKey());
        var pair = sources.lock(dialogId, actor);
        sources.requireActive(pair);
        var receipt = chat.receipt(actor, "CALL_CREATE", dialogId, body.requestKey(), device);
        if (receipt.resourceId().isPresent()) return get(actor, receipt.resourceId().orElseThrow());
        long peer = pair.peer(actor);
        requireSession(actor, session);
        if (chat.consent(actor).requiresReview() || chat.consent(peer).requiresReview()) {
            throw new ApiException(403, "CONSENT_REQUIRED", "双方须确认当前聊天条款");
        }
        requireDisclosure(pair);
        var now = now();
        boolean occupied = jdbc.sql("SELECT COUNT(*) FROM im_call_member WHERE occupied_user_id IN (?,?)")
                .params(actor, peer).query(Integer.class).single() > 0;
        long callId = chat.insert("""
                INSERT INTO im_call(dialog_id,caller_id,callee_id,room_key,rtc_app_id,status,dialed_at,ended_at,end_reason)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, dialogId, actor, peer, key(), rtc.appId(), occupied ? State.BUSY.name() : State.RINGING.name(),
                now, occupied ? now : null, occupied ? "BUSY" : null);
        if (occupied) {
            chat.appendCallCard(pair, actor, callId);
        } else {
            jdbc.sql("""
                    INSERT INTO im_call_member(call_id,user_id,rtc_uid,occupied_user_id,device_hash,session_hash)
                    VALUES (?,?,?,?,?,?), (?,?,?,?,NULL,NULL)
                    """).params(callId, actor, key(), actor, ChatService.hash(device), session,
                            callId, peer, key(), peer).update();
        }
        chat.saveReceipt(receipt, callId);
        var row = row(callId);
        push(row);
        return view(row, actor);
    }

    ChatModels.Page<Call> list(long actor, String dialog, boolean activeOnly, String cursor, int limit) {
        if (limit < 1 || limit > 100) {
            throw ApiException.field("limit", "VALUE_INVALID", "每页须为 1—100 条");
        }
        Long dialogId = dialog == null ? null : id(dialog);
        if (dialogId != null) chat.memberDialog(dialogId, actor);
        String scope = "chat-calls:" + dialogId + ":" + activeOnly;
        String identity = Long.toString(actor);
        long before = cursors.decode(scope, identity, cursor).map(ChatService::id).orElse(Long.MAX_VALUE);
        var query = jdbc.sql(SELECT + " WHERE :actor IN (c.caller_id,c.callee_id) AND c.id<:before AND " + VISIBLE
                + (dialogId == null ? "" : " AND c.dialog_id=:dialog")
                + (activeOnly ? " AND c.ended_at IS NULL" : "") + " ORDER BY c.id DESC LIMIT :limit")
                .param("actor", actor).param("before", before).param("limit", limit + 1);
        if (dialogId != null) query.param("dialog", dialogId);
        var rows = query.query(ChatCalls::mapRow).list();
        boolean more = rows.size() > limit;
        var page = rows.stream().limit(limit).map(row -> view(row, actor)).toList();
        var next = more ? cursors.encode(scope, identity, page.getLast().callId()) : null;
        return new ChatModels.Page<>(page, more, next);
    }

    Call get(long actor, long callId) {
        return view(visible(actor, callId), actor);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Call action(long actor, byte[] session, long callId, Change body) {
        var first = own(actor, callId);
        var pair = sources.lock(first.dialog(), actor);
        var row = visible(actor, callId);
        String device = device(body.deviceKey());
        var receipt = chat.receipt(actor, "CALL_ACTION", callId, body.requestKey(),
                body.action() + "|" + body.expectedVersion() + "|" + device);
        if (receipt.resourceId().isPresent()) return view(row, actor);
        requireVersion(row, body.expectedVersion());
        if (!row.state().live() || due(row, now())) throw invalidState();
        requireSession(actor, session);
        switch (body.action()) {
            case ACCEPT -> {
                requireAvailable();
                requireCallee(row, actor);
                sources.requireActive(pair);
                requireDisclosure(pair);
                if (row.mediaRevoked() || !rtc.matches(row.appId()) || !boundSession(member(row.id(), row.caller()))) {
                    throw invalidState();
                }
                jdbc.sql("""
                        UPDATE im_call_member SET device_hash=?,session_hash=? WHERE call_id=? AND user_id=?
                        """).params(ChatService.hash(device), session, callId, actor).update();
                jdbc.sql("UPDATE im_call SET status='CONNECTING',version=version+1,accepted_at=? WHERE id=?")
                        .params(now(), callId).update();
                push(row(callId));
            }
            case REJECT -> {
                requireCallee(row, actor);
                finish(pair, row, State.REJECTED, "REJECTED");
            }
            case CANCEL -> {
                if (row.state() != State.RINGING || row.caller() != actor) throw invalidState();
                requireDevice(row, actor, session, device);
                finish(pair, row, State.CANCELED, "CANCELED");
            }
            case HANGUP -> {
                if (row.state() != State.CONNECTING && row.state() != State.ACTIVE) throw invalidState();
                requireDevice(row, actor, session, device);
                finish(pair, row, ended(row), "HANGUP");
            }
            case STOP_RECORDING -> {
                requireDevice(row, actor, session, device);
                if (jdbc.sql("""
                        UPDATE im_call_recording SET stopped_at=NOW(3),status='FINALIZING'
                        WHERE call_id=? AND status IN ('STARTING','RECORDING') AND stopped_at IS NULL
                        """).param(callId).update() == 0) throw invalidState();
                jdbc.sql("UPDATE im_call SET version=version+1 WHERE id=?").param(callId).update();
                push(row(callId));
            }
        }
        chat.saveReceipt(receipt, callId);
        return view(row(callId), actor);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Credential credentials(long actor, byte[] session, long callId, Device request) {
        var first = own(actor, callId);
        var pair = sources.lock(first.dialog(), actor);
        var row = requireConnection(actor, callId);
        sources.requireActive(pair);
        requireDisclosure(pair);
        var self = requireDevice(row, actor, session, device(request.deviceKey()));
        var peer = member(callId, pair.peer(actor));
        if (!boundSession(peer)) throw invalidState();
        var expires = now().plusSeconds(TOKEN_SECONDS).truncatedTo(ChronoUnit.SECONDS);
        var result = rtc.credential(row.room(), self.rtcUid(), peer.rtcUid(), expires);
        jdbc.sql("UPDATE im_call_member SET issued_until=? WHERE call_id=? AND user_id=?")
                .params(expires, callId, actor).update();
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Call readiness(long actor, byte[] session, long callId, MediaReadiness request) {
        var first = own(actor, callId);
        var pair = sources.lock(first.dialog(), actor);
        var row = requireConnection(actor, callId);
        sources.requireActive(pair);
        requireDisclosure(pair);
        var self = requireDevice(row, actor, session, device(request.deviceKey()));
        if (self.issuedUntil() == null || !self.issuedUntil().isAfter(now())) throw invalidState();
        if (self.audioReady() != request.ready()) {
            jdbc.sql("UPDATE im_call_member SET audio_ready=? WHERE call_id=? AND user_id=?")
                    .params(request.ready(), callId, actor).update();
        }
        return view(row, actor);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    ChatModels.Done hide(long actor, long callId) {
        var first = own(actor, callId);
        sources.lock(first.dialog(), actor);
        if (row(callId).state().live()) throw invalidState();
        var message = jdbc.sql("SELECT id FROM im_message WHERE call_id=?").param(callId).query(Long.class).single();
        return chat.hideMessage(actor, message);
    }

    @EventListener
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void friendshipRemoved(ChatService.FriendshipRemoved event) {
        var pair = sources.lock(event.dialogId(), event.actor());
        jdbc.sql(SELECT + " WHERE c.dialog_id=? AND c.ended_at IS NULL").param(event.dialogId())
                .query(ChatCalls::mapRow).list().forEach(row -> finish(pair, row, ended(row), "FRIENDSHIP_ENDED"));
    }

    List<Long> live() {
        return jdbc.sql("SELECT id FROM im_call WHERE ended_at IS NULL ORDER BY id").query(Long.class).list();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Probe advance(long id) {
        var first = row(id);
        var pair = sources.lock(first.dialog(), first.caller());
        var row = row(id);
        if (!row.state().live()) return null;
        var now = now();
        if (due(row, now)) {
            if (row.state() == State.RINGING) finish(pair, row, State.MISSED, "RING_TIMEOUT");
            else finish(pair, row, State.FAILED, "CONNECTION_TIMEOUT");
            return null;
        }
        if (!rtc.matches(row.appId())) {
            finish(pair, row, ended(row), "RTC_DISABLED");
            return null;
        }
        if (row.mediaRevoked() || !acknowledged(row.caller()) || !acknowledged(row.callee())) {
            finish(pair, row, ended(row), "MEDIA_PERMISSION_ENDED");
            return null;
        }
        var caller = member(id, row.caller());
        if (!boundSession(caller)
                || row.state() != State.RINGING && !boundSession(member(id, row.callee()))) {
            finish(pair, row, ended(row), "SESSION_ENDED");
            return null;
        }
        if (row.state() == State.RINGING) return null;
        boolean recording = jdbc.sql("SELECT COUNT(*) FROM im_call_recording WHERE call_id=? AND status IN ('STARTING','RECORDING','FINALIZING')")
                .param(id).query(Integer.class).single() > 0;
        return new Probe(row.id(), row.room(), recording);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    void observed(Probe probe, Set<String> online) {
        var first = row(probe.id());
        var pair = sources.lock(first.dialog(), first.caller());
        var row = row(probe.id());
        if (row.state() != State.CONNECTING && row.state() != State.ACTIVE) return;
        var now = now();
        if (due(row, now)) {
            finish(pair, row, State.FAILED, "CONNECTION_TIMEOUT");
            return;
        }
        var caller = member(row.id(), row.caller());
        var callee = member(row.id(), row.callee());
        if (!boundSession(caller) || !boundSession(callee)) {
            finish(pair, row, ended(row), "SESSION_ENDED");
            return;
        }
        if (row.mediaRevoked() || !acknowledged(row.caller()) || !acknowledged(row.callee())) {
            finish(pair, row, ended(row), "MEDIA_PERMISSION_ENDED");
            return;
        }
        if (online == null) {
            if (row.state() == State.ACTIVE && deadlineReached(row.lastObserved(), OBSERVATION_SECONDS, now)) {
                finish(pair, row, State.ENDED, "ROOM_UNAVAILABLE");
            }
            return;
        }
        if (online.stream().anyMatch(uid -> !uid.equals(caller.rtcUid()) && !uid.equals(callee.rtcUid()))) {
            finish(pair, row, row.state() == State.ACTIVE ? State.ENDED : State.FAILED, "UNEXPECTED_PARTICIPANT");
            return;
        }
        boolean connected = online.contains(caller.rtcUid()) && online.contains(callee.rtcUid())
                && caller.audioReady() && callee.audioReady();
        if (row.state() == State.CONNECTING) {
            if (connected) {
                jdbc.sql("""
                        UPDATE im_call SET status='ACTIVE',version=version+1,connected_at=?,last_observed_at=?
                        WHERE id=?
                        """).params(now, now, row.id()).update();
                push(row(row.id()));
            }
        } else if (connected) {
            jdbc.sql("UPDATE im_call SET last_observed_at=?,missing_since=NULL WHERE id=?").params(now, row.id()).update();
        } else if (deadlineReached(row.missingSince(), DISCONNECT_SECONDS, now)) {
            finish(pair, row, State.ENDED, "MEDIA_DISCONNECTED");
        } else {
            jdbc.sql("UPDATE im_call SET last_observed_at=?,missing_since=COALESCE(missing_since,?) WHERE id=?")
                    .params(now, now, row.id()).update();
        }
    }

    List<CloseTask> pendingClosures() {
        return jdbc.sql("""
                SELECT id,room_key,rtc_app_id FROM im_call WHERE close_after<=? ORDER BY close_after,id LIMIT 8
                """).param(now()).query((r, i) -> new CloseTask(r.getLong(1), r.getString(2), r.getString(3))).list();
    }

    @Transactional
    void closureCompleted(long call, boolean success) {
        var next = success ? null : now().plusSeconds(12);
        jdbc.sql("UPDATE im_call SET close_after=? WHERE id=? AND close_after IS NOT NULL")
                .params(next, call).update();
    }

    private void finish(ChatService.Pair pair, Row row, State status, String reason) {
        var now = now();
        boolean issued = jdbc.sql("SELECT COUNT(*) FROM im_call_member WHERE call_id=? AND issued_until IS NOT NULL")
                .param(row.id()).query(Integer.class).single() > 0;
        jdbc.sql("""
                UPDATE im_call SET status=?,version=version+1,ended_at=?,end_reason=?,close_after=? WHERE id=?
                """).params(status.name(), now, reason, issued ? now : null, row.id()).update();
        jdbc.sql("""
                UPDATE im_call_member SET occupied_user_id=NULL,session_hash=NULL,device_hash=NULL,audio_ready=FALSE
                WHERE call_id=?
                """).param(row.id()).update();
        jdbc.sql("""
                UPDATE im_call_recording SET stopped_at=COALESCE(stopped_at,?),
                  status=IF(status IN ('STARTING','RECORDING'),'FINALIZING',status)
                WHERE call_id=?
                """).params(now, row.id()).update();
        chat.appendCallCard(pair, row.caller(), row.id());
        push(row(row.id()));
    }

    private Row requireConnection(long actor, long id) {
        var row = visible(actor, id);
        if (!rtc.matches(row.appId())) throw unavailable();
        if (row.mediaRevoked() || row.state() != State.CONNECTING && row.state() != State.ACTIVE || due(row, now())) {
            throw invalidState();
        }
        return row;
    }

    private static boolean due(Row row, Instant now) {
        return row.state() == State.RINGING && deadlineReached(row.dialed(), RING_SECONDS, now)
                || row.state() == State.CONNECTING && deadlineReached(row.accepted(), CONNECT_SECONDS, now);
    }

    private static boolean deadlineReached(Instant initial, int seconds, Instant now) {
        return initial != null && !initial.plusSeconds(seconds).isAfter(now);
    }

    private static State ended(Row row) {
        return row.state() == State.ACTIVE ? State.ENDED : State.CANCELED;
    }

    private boolean boundSession(Member member) {
        return member.session() != null && sessions.matchesActiveUserSession(member.user(), member.session());
    }

    private void requireDisclosure(ChatService.Pair pair) {
        if (!acknowledged(pair.low()) || !acknowledged(pair.high())) {
            throw new ApiException(403, "CONSENT_REQUIRED", "双方须知悉并启用语音通话");
        }
    }

    private boolean acknowledged(long actor) {
        return jdbc.sql("SELECT 1 FROM im_rtc_disclosure WHERE user_id=? AND policy_version=?")
                .params(actor, rtc.disclosureVersion()).query(Integer.class).optional().isPresent();
    }

    private void requireSession(long actor, byte[] session) {
        if (session == null || !sessions.matchesActiveUserSession(actor, session)) {
            throw new ApiException(401, "UNAUTHENTICATED", "登录已失效，请重新登录");
        }
    }

    private Member requireDevice(Row row, long actor, byte[] session, String device) {
        requireSession(actor, session);
        var member = member(row.id(), actor);
        if (member.device() == null || member.session() == null
                || !MessageDigest.isEqual(member.device(), ChatService.hash(device))
                || !MessageDigest.isEqual(member.session(), session)) {
            throw new ApiException(403, "FORBIDDEN", "此通话由另一个页面或设备控制");
        }
        return member;
    }

    private Member member(long call, long actor) {
        return jdbc.sql("SELECT * FROM im_call_member WHERE call_id=? AND user_id=?").params(call, actor)
                .query((r, i) -> new Member(r.getLong("user_id"), r.getString("rtc_uid"), r.getBytes("session_hash"),
                        r.getBytes("device_hash"), r.getBoolean("audio_ready"), instant(r, "issued_until")))
                .optional().orElseThrow(ChatCalls::invalidState);
    }

    private Row own(long actor, long id) {
        var row = row(id);
        if (row.caller() != actor && row.callee() != actor) throw ApiException.notFound();
        return row;
    }

    private Row row(long id) {
        return jdbc.sql(SELECT + " WHERE c.id=?").param(id).query(ChatCalls::mapRow)
                .optional().orElseThrow(ApiException::notFound);
    }

    private Row visible(long actor, long id) {
        return jdbc.sql(SELECT + " WHERE c.id=:id AND :actor IN (c.caller_id,c.callee_id) AND " + VISIBLE)
                .param("actor", actor).param("id", id).query(ChatCalls::mapRow).optional().orElseThrow(ApiException::notFound);
    }

    private void push(Row row) {
        var frame = Map.<String, Object>of("type", "call.changed", "callId", Long.toString(row.id()),
                "version", Integer.toString(row.version()));
        events.publishEvent(new ChatService.Push(row.caller(), frame));
        events.publishEvent(new ChatService.Push(row.callee(), frame));
    }

    private Call view(Row row, long actor) {
        var duration = row.connected() == null ? 0 : Math.max(0,
                Duration.between(row.connected(), row.ended() == null ? now() : row.ended()).toMillis());
        var recording = jdbc.sql("SELECT status FROM im_call_recording WHERE call_id=?")
                .param(row.id()).query(String.class).optional().orElse("OFF");
        boolean audio = jdbc.sql("SELECT COUNT(*) FROM im_call_slice s JOIN im_call_recording r ON r.call_id=s.call_id WHERE s.call_id=? AND s.audio IS NOT NULL AND r.expires_at>NOW(3)")
                .param(row.id()).query(Integer.class).single() > 0;
        Boolean agreed = jdbc.sql("SELECT recording_agreed FROM im_call_member WHERE call_id=? AND user_id=?")
                .params(row.id(), actor).query((r, i) -> r.getObject(1, Boolean.class)).list().stream()
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        boolean peerAgreed = jdbc.sql("SELECT COUNT(*) FROM im_call_member WHERE call_id=? AND user_id<>? AND recording_agreed=TRUE")
                .params(row.id(), actor).query(Integer.class).single() > 0;
        return new Call(Long.toString(row.id()), Long.toString(row.dialog()), Long.toString(row.caller()),
                Long.toString(row.callee()), actor == row.caller() ? row.calleeName() : row.callerName(),
                Integer.toString(row.version()), row.state(), recording, row.dialed(), row.accepted(), row.connected(),
                row.ended(), row.reason(), duration, audio, recordingStore.enabled(), agreed, peerAgreed);
    }

    Call recordingDevice(long actor, byte[] session, long id, String device) {
        var row = visible(actor, id);
        if (row.state() != State.ACTIVE) throw invalidState();
        requireDevice(row, actor, session, device(device));
        return view(row, actor);
    }

    private static Row mapRow(ResultSet r, int index) throws SQLException {
        return new Row(r.getLong("id"), r.getLong("dialog_id"), r.getLong("caller_id"), r.getLong("callee_id"),
                r.getString("caller_name"), r.getString("callee_name"), r.getString("room_key"), r.getString("rtc_app_id"),
                State.valueOf(r.getString("status")), r.getInt("version"), instant(r, "dialed_at"), instant(r, "accepted_at"),
                instant(r, "connected_at"), instant(r, "ended_at"), r.getString("end_reason"),
                instant(r, "missing_since"), instant(r, "last_observed_at"), r.getBoolean("media_revoked"));
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MILLIS); }

    private static Instant instant(ResultSet result, String name) throws SQLException {
        Timestamp value = result.getTimestamp(name);
        return value == null ? null : value.toInstant();
    }

    private static String device(String raw) {
        try {
            var value = UUID.fromString(raw).toString();
            if (value.equalsIgnoreCase(raw)) return value;
        } catch (IllegalArgumentException ignored) { }
        throw ApiException.field("deviceKey", "VALUE_INVALID", "设备绑定键须为 UUID");
    }

    private static String key() { return UUID.randomUUID().toString().replace("-", ""); }

    private static void requireCallee(Row row, long actor) {
        if (row.callee() != actor || row.state() != State.RINGING) throw invalidState();
    }

    private static void requireVersion(Row row, String expected) {
        if (!Integer.toString(row.version()).equals(expected)) {
            throw new ApiException(409, "VERSION_CONFLICT", "呼叫状态已变化，请重新读取",
                    Map.of("fieldErrors", List.of(), "currentVersion", Integer.toString(row.version())));
        }
    }

    private void requireAvailable() {
        if (!rtc.enabled()) throw unavailable();
    }

    private static ApiException unavailable() {
        return new ApiException(503, "SERVICE_UNAVAILABLE", "当前环境未开放语音通话");
    }

    private static ApiException invalidState() {
        return new ApiException(409, "INVALID_STATE", "当前呼叫状态无法执行此操作");
    }

    record Probe(long id, String room, boolean recording) {}
    record CloseTask(long id, String room, String appId) {}
    private record Member(long user, String rtcUid, byte[] session, byte[] device, boolean audioReady, Instant issuedUntil) {}
    private record Row(long id, long dialog, long caller, long callee, String callerName, String calleeName,
                       String room, String appId, State state, int version, Instant dialed, Instant accepted,
                       Instant connected, Instant ended, String reason, Instant missingSince, Instant lastObserved,
                       boolean mediaRevoked) {}
}
