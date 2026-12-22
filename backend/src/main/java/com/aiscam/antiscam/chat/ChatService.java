package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatModels.*;

import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.username.Username;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ChatService {
    private static final BigInteger MAX_UNSIGNED = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
    private static final String INVITES = """
            SELECT r.*, a.username AS applicant_name, b.username AS recipient_name
            FROM im_friend_request r JOIN sys_user a ON a.id=r.applicant_id
            JOIN sys_user b ON b.id=r.recipient_id
            """;
    private static final String VISIBLE = """
            NOT EXISTS (SELECT 1 FROM im_message_hidden h WHERE h.message_id=m.id AND h.user_id=:actor)
            """;
    private static final String MESSAGE_FIELDS = "m.*, IF(m.author_id<>:actor,a.recipient_played,NULL) AS voice_played";
    private static final String MESSAGE_FROM = " FROM im_message m LEFT JOIN im_voice_audio a ON a.message_id=m.id ";
    private static final String MEMBERSHIPS = """
            FROM im_dialog_member dm JOIN im_dialog d ON d.id=dm.dialog_id
            JOIN sys_user peer ON peer.id=IF(d.low_user_id=dm.user_id,d.high_user_id,d.low_user_id)
            WHERE dm.user_id=:actor
            """;
    private final JdbcClient jdbc;
    private final UserRepository users;
    private final SignedCursor cursors;
    private final ApplicationEventPublisher events;
    private final ChatProcessingConfig processing;
    private final ChatPresence presence;

    ChatService(JdbcClient jdbc, UserRepository users, ApplicationEventPublisher events,
            ChatProcessingConfig processing, ChatPresence presence) {
        this.jdbc = jdbc;
        this.users = users;
        this.cursors = new SignedCursor();
        this.events = events;
        this.processing = processing;
        this.presence = presence;
    }

    Consent consent(long actor) {
        var policy = processing.policyVersion();
        return jdbc.sql("SELECT * FROM im_consent WHERE user_id=? ORDER BY version DESC LIMIT 1").param(actor)
                .query((r, i) -> {
                    boolean review = !policy.equals(r.getString("policy_version"));
                    return new Consent(false, !review && processing.asr() != null && r.getBoolean("transcription"),
                            !review && processing.model() != null && r.getBoolean("analysis"), policy, r.getString("version"), review);
                }).optional().orElseGet(() -> new Consent(false, false, false, policy, "0", true));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Consent updateConsent(long actor, ConsentWrite body) {
        users.lockById(actor).orElseThrow(ApiException::notFound);
        var expected = sequence(body.expectedVersion());
        var receipt = receipt(actor, "CONSENT", actor, body.requestKey(), expected + "|" + body.policyVersion()
                + "|" + body.recording() + "|" + body.transcription() + "|" + body.analysis());
        var current = consent(actor);
        if (receipt.resourceId().isPresent()) return current;
        if (!expected.toString().equals(current.version()) || !current.policyVersion().equals(body.policyVersion())) {
            throw new ApiException(409, "VERSION_CONFLICT", "授权状态已更新，请重新读取",
                    Map.of("fieldErrors", List.of(), "currentVersion", current.version()));
        }
        if (body.recording() || body.transcription() && processing.asr() == null
                || body.analysis() && processing.model() == null) {
            throw new ApiException(403, "CONSENT_REQUIRED", "当前环境尚未开放此项授权");
        }
        var next = expected.add(BigInteger.ONE);
        jdbc.sql("""
                INSERT INTO im_consent (user_id,version,policy_version,recording,transcription,analysis)
                VALUES (?,?,?,?,?,?)
                """).params(actor, next, current.policyVersion(), body.recording(), body.transcription(), body.analysis()).update();
        saveReceipt(receipt, 0);
        changed(actor, actor, Map.of("type", "notice.changed"));
        if (current.transcription() && !body.transcription() || current.analysis() && !body.analysis()) {
            jdbc.sql("""
                    SELECT d.* FROM im_dialog_member dm JOIN im_dialog d ON d.id=dm.dialog_id WHERE dm.user_id=?
                    """).param(actor).query(ChatService::pairRow).list().forEach(dialog -> {
                changed(actor, dialog.peer(actor), Map.of("type", "dialog.changed", "dialogId", Long.toString(dialog.id())));
                changed(dialog.peer(actor), dialog.peer(actor), Map.of("type", "notice.changed"));
            });
        }
        return consent(actor);
    }

    Lookup lookup(long actor, String raw) {
        var username = Username.normalize(raw);
        Username.validate(username);
        return new Lookup(users.findByUsernameKey(Username.key(username))
                .filter(user -> user.getRole() == UserRole.USER && user.getId() != actor)
                .map(user -> {
                    var relation = pair(actor, user.getId())
                            .map(dialog -> switch (dialog.status()) {
                                case "ACTIVE" -> "ACTIVE";
                                case "PENDING" -> actor == Long.parseLong(inviteFor(dialog).applicant().userId())
                                        ? "OUTGOING" : "INCOMING";
                                default -> "NONE";
                            }).orElse("NONE");
                    return List.of(new Match(new UserView(user.getId().toString(), user.getUsername()), relation));
                }).orElseGet(List::of));
    }

    Page<Invite> invites(long actor, Direction direction, String cursor, int limit) {
        var scope = "chat:invites:" + direction;
        var predicate = switch (direction) {
            case INCOMING -> "r.recipient_id=:actor";
            case OUTGOING -> "r.applicant_id=:actor";
            case null -> "(r.applicant_id=:actor OR r.recipient_id=:actor)";
        };
        var rows = jdbc.sql(INVITES + " WHERE " + predicate + " AND r.id<:before ORDER BY r.id DESC LIMIT :limit")
                .param("actor", actor).param("before", before(scope, actor, cursor)).param("limit", checkLimit(limit) + 1)
                .query(ChatService::invite).list();
        return page(scope, actor, rows, limit, Invite::inviteId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Invite requestFriend(long actor, String target, String requestKey) {
        requireConsent(actor);
        long peer = id(target);
        if (peer == actor) throw ApiException.notFound();
        users.findById(peer).filter(user -> user.getRole() == UserRole.USER).orElseThrow(ApiException::notFound);
        long low = Math.min(actor, peer);
        long high = Math.max(actor, peer);
        jdbc.sql("""
                INSERT INTO im_dialog (low_user_id, high_user_id) VALUES (?,?)
                ON DUPLICATE KEY UPDATE id=id
                """).params(low, high).update();
        var dialog = jdbc.sql("SELECT * FROM im_dialog WHERE low_user_id=? AND high_user_id=? FOR UPDATE")
                .params(low, high).query(ChatService::pairRow).single();
        var receipt = receipt(actor, "INVITE", dialog.id(), requestKey, target);
        if (receipt.resourceId().isPresent()) return invite(receipt.resourceId().get());
        if ("ACTIVE".equals(dialog.status())) throw state("已经是好友");
        Invite result;
        if ("PENDING".equals(dialog.status())) {
            result = inviteFor(dialog);
        } else {
            long requestNo = dialog.requestNo() + 1;
            jdbc.sql("UPDATE im_dialog SET status='PENDING', request_no=? WHERE id=?").params(requestNo, dialog.id()).update();
            long inviteId = insert("INSERT INTO im_friend_request (dialog_id,request_no,applicant_id,recipient_id,status)"
                    + " VALUES (?,?,?,?,'PENDING')", dialog.id(), requestNo, actor, peer);
            result = invite(inviteId);
            events.publishEvent(new Push(actor, Map.of("type", "contact.changed")));
            notifyContact(peer, result, result.applicant());
        }
        saveReceipt(receipt, id(result.inviteId()));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Invite decide(long actor, long inviteId, InviteDecision body) {
        requireConsent(actor);
        var parent = jdbc.sql("SELECT dialog_id FROM im_friend_request WHERE id=? AND recipient_id=?")
                .params(inviteId, actor).query(Long.class).optional().orElseThrow(ApiException::notFound);
        var locked = lockDialog(parent, actor);
        // Read the latest decision after acquiring the pair lock, including on concurrent retries.
        var status = jdbc.sql("SELECT status FROM im_friend_request WHERE id=? FOR UPDATE").param(inviteId)
                .query(String.class).single();
        var receipt = receipt(actor, "DECIDE", inviteId, body.requestKey(), body.action().name());
        if (receipt.resourceId().isPresent()) return invite(inviteId);
        if (!"PENDING".equals(status) || !"PENDING".equals(locked.status())) throw state("申请已处理");
        boolean accept = body.action() == Action.ACCEPT;
        jdbc.sql("UPDATE im_friend_request SET status=?,decided_at=CURRENT_TIMESTAMP(3) WHERE id=?")
                .params(accept ? "ACCEPTED" : "REJECTED", inviteId).update();
        jdbc.sql("UPDATE im_dialog SET status=? WHERE id=?").params(accept ? "ACTIVE" : "NONE", parent).update();
        if (accept) {
            jdbc.sql("""
                    INSERT INTO im_dialog_member (dialog_id,user_id) VALUES (?,?),(?,?)
                    ON DUPLICATE KEY UPDATE read_seq=read_seq
                    """).params(parent, locked.low(), parent, locked.high()).update();
        }
        saveReceipt(receipt, inviteId);
        var result = invite(inviteId);
        events.publishEvent(new Push(actor, Map.of("type", "contact.changed")));
        notifyContact(id(result.applicant().userId()), result, result.recipient());
        return result;
    }

    private void notifyContact(long recipient, Invite invite, UserView peer) {
        events.publishEvent(new Push(recipient, Map.of("type", "contact.changed", "inviteId", invite.inviteId(),
                "inviteStatus", invite.status(), "peerUsername", peer.username())));
    }

    Page<Friend> friends(long actor, String cursor, int limit) {
        var scope = "chat:friends";
        var rows = jdbc.sql("SELECT d.id,d.request_no,peer.id AS peer_id,peer.username " + MEMBERSHIPS
                        + " AND d.status='ACTIVE' AND d.id<:before ORDER BY d.id DESC LIMIT :limit")
                .param("actor", actor).param("before", before(scope, actor, cursor)).param("limit", checkLimit(limit) + 1)
                .query((r, i) -> new Friend(peer(r), r.getString("id"), r.getString("request_no"),
                        presence.online(r.getLong("peer_id")))).list();
        return page(scope, actor, rows, limit, Friend::dialogId);
    }

    List<Long> friendIds(long actor) {
        return jdbc.sql("SELECT peer.id " + MEMBERSHIPS + " AND d.status='ACTIVE'")
                .param("actor", actor).query(Long.class).list();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Done removeFriend(long actor, long peer, long dialogId, long requestNo) {
        var dialog = lockDialog(dialogId, actor);
        if (dialog.peer(actor) != peer) throw ApiException.notFound();
        if (dialog.requestNo() != requestNo || "PENDING".equals(dialog.status())) throw state("好友关系已更新");
        if ("ACTIVE".equals(dialog.status())) {
            jdbc.sql("UPDATE im_dialog SET status='NONE' WHERE id=?").param(dialogId).update();
            events.publishEvent(new FriendshipRemoved(dialogId, actor));
            changed(actor, peer, Map.of("type", "contact.changed"));
        }
        return new Done(true);
    }

    Page<Dialog> dialogs(long actor, String cursor, int limit) {
        var scope = "chat:dialogs";
        var boundary = cursors.decode(scope, Long.toString(actor), cursor)
                .orElse("9999-12-31 23:59:59.999/" + Long.MAX_VALUE).split("/", 2);
        var rows = jdbc.sql("""
                SELECT d.id,d.status,d.last_seq,dm.read_seq,
                  (SELECT pm.read_seq FROM im_dialog_member pm WHERE pm.dialog_id=d.id AND pm.user_id=peer.id) AS peer_read_seq,
                  peer.id AS peer_id,peer.username,
                  COALESCE((SELECT m.sent_at FROM im_message m WHERE m.dialog_id=d.id AND
                """ + VISIBLE + """
                  ORDER BY m.seq DESC LIMIT 1), dm.created_at) AS activity,
                  (SELECT COUNT(*) FROM im_message m WHERE m.dialog_id=d.id AND m.author_id<>:actor
                  AND m.seq>dm.read_seq AND
                """ + VISIBLE + ") AS unread " + MEMBERSHIPS + """
                  HAVING activity<:activity OR (activity=:activity AND d.id<:before)
                  ORDER BY activity DESC,d.id DESC LIMIT :limit
                """).param("actor", actor).param("activity", boundary[0]).param("before", id(boundary[1]))
                .param("limit", checkLimit(limit) + 1)
                .query((r, i) -> new DialogRow(r.getString("id"), peer(r), "ACTIVE".equals(r.getString("status")),
                        r.getString("last_seq"), r.getString("read_seq"), r.getString("peer_read_seq"),
                        r.getInt("unread"), r.getString("activity"))).list();
        var result = page(scope, actor, rows, limit, row -> row.activity() + "/" + row.id());
        return new Page<>(result.items().stream().map(row -> new Dialog(row.id(), row.peer(), row.active(), row.lastSeq(),
                row.readSeq(), row.peerReadSeq(), row.unread(), latest(actor, id(row.id())))).toList(), result.hasMore(), result.nextCursor());
    }

    MessagePage messages(long actor, long dialogId, String cursor, String after, String through, int limit) {
        var dialog = memberDialog(dialogId, actor);
        checkLimit(limit);
        if (after != null && cursor != null || after == null && through != null) {
            throw ApiException.field("afterSeq", "VALUE_INVALID", "历史游标和增量位点不能混用");
        }
        if (after != null) {
            var start = sequence(after);
            var upper = through == null ? dialog.lastSeq() : sequence(through);
            if (upper.compareTo(dialog.lastSeq()) > 0 || upper.compareTo(start) < 0) {
                throw ApiException.field("throughSeq", "VALUE_INVALID", "增量位点超出已提交范围");
            }
            var scanned = jdbc.sql("SELECT " + MESSAGE_FIELDS + ", NOT (" + VISIBLE + ") AS hidden"
                    + MESSAGE_FROM + "WHERE dialog_id=:dialog AND seq>:after AND seq<=:upper ORDER BY seq LIMIT :limit")
                    .param("dialog", dialogId).param("actor", actor).param("after", start)
                    .param("upper", upper).param("limit", limit)
                    .query((r, i) -> new Scanned(r.getString("seq"), r.getBoolean("hidden") ? null : message(r, i))).list();
            var end = scanned.size() < limit ? upper : sequence(scanned.getLast().seq());
            return new MessagePage(scanned.stream().map(Scanned::message).filter(java.util.Objects::nonNull).toList(),
                    end.compareTo(upper) < 0, upper.toString(), end.toString(), null);
        }
        var scope = "chat:messages:" + dialogId;
        var position = cursors.decode(scope, Long.toString(actor), cursor).map(value -> value.split("/", 2));
        var upper = position.map(value -> sequence(value[1])).orElse(dialog.lastSeq());
        var sql = "SELECT " + MESSAGE_FIELDS + MESSAGE_FROM + "WHERE dialog_id=:dialog AND seq<=:upper AND " + VISIBLE
                + (position.isPresent() ? " AND seq<:before" : "") + " ORDER BY seq DESC LIMIT :limit";
        var query = jdbc.sql(sql).param("dialog", dialogId).param("actor", actor).param("limit", limit + 1)
                .param("upper", upper);
        position.ifPresent(value -> query.param("before", sequence(value[0])));
        var rows = query.query(ChatService::message).list();
        var result = page(scope, actor, rows, limit, item -> item.seq() + "/" + upper);
        var display = new java.util.ArrayList<>(result.items());
        Collections.reverse(display);
        return new MessagePage(display, result.hasMore(), upper.toString(), upper.toString(), result.nextCursor());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Read markRead(long actor, long dialogId, Read body) {
        var dialog = lockDialog(dialogId, actor);
        memberDialog(dialogId, actor);
        var requested = sequence(body.readSeq());
        if (requested.compareTo(dialog.lastSeq()) > 0) throw ApiException.field("readSeq", "VALUE_INVALID", "已读位置超过会话末尾");
        var previous = jdbc.sql("SELECT read_seq FROM im_dialog_member WHERE dialog_id=? AND user_id=? FOR UPDATE")
                .params(dialogId, actor).query(String.class).single();
        jdbc.sql("UPDATE im_dialog_member SET read_seq=? WHERE dialog_id=? AND user_id=? AND read_seq<?")
                .params(requested, dialogId, actor, requested).update();
        var current = jdbc.sql("SELECT read_seq FROM im_dialog_member WHERE dialog_id=? AND user_id=? FOR UPDATE")
                .params(dialogId, actor).query(String.class).single();
        if (new BigInteger(current).compareTo(new BigInteger(previous)) > 0) {
            events.publishEvent(new Push(dialog.peer(actor), Map.of("type", "dialog.read",
                    "dialogId", Long.toString(dialogId), "readSeq", current)));
        }
        return new Read(current);
    }

    Message getMessage(long actor, long messageId) {
        return jdbc.sql("SELECT " + MESSAGE_FIELDS + MESSAGE_FROM + """
                JOIN im_dialog_member dm ON dm.dialog_id=m.dialog_id
                WHERE dm.user_id=:actor AND m.id=:id AND
                """ + VISIBLE).param("actor", actor).param("id", messageId).query(ChatService::message)
                .optional().orElseThrow(ApiException::notFound);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Done hideMessage(long actor, long messageId) {
        long dialog = jdbc.sql("""
                SELECT m.dialog_id FROM im_message m JOIN im_dialog_member dm ON dm.dialog_id=m.dialog_id
                WHERE m.id=? AND dm.user_id=?
                """).params(messageId, actor).query(Long.class).optional().orElseThrow(ApiException::notFound);
        lockDialog(dialog, actor);
        jdbc.sql("INSERT INTO im_message_hidden VALUES (?,?) ON DUPLICATE KEY UPDATE message_id=message_id")
                .params(actor, messageId).update();
        int hiddenBy = jdbc.sql("SELECT COUNT(*) FROM im_message_hidden WHERE message_id=?")
                .param(messageId).query(Integer.class).single();
        if (hiddenBy == 2) {
            jdbc.sql("DELETE FROM im_voice_audio WHERE message_id=?").param(messageId).update();
            jdbc.sql("UPDATE im_message SET kind='DELETED',text=NULL,duration_ms=NULL WHERE id=? AND kind<>'CALL'")
                    .param(messageId).update();
        }
        changed(actor, actor, Map.of("type", "dialog.changed", "dialogId", Long.toString(dialog)));
        return new Done(true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Message sendText(long actor, long dialogId, String requestKey, String text) {
        if (text == null || text.isBlank() || text.codePointCount(0, text.length()) > 2000) {
            throw ApiException.field("text", "VALUE_INVALID", "请输入 1—2000 个字符");
        }
        var dialog = lockDialog(dialogId, actor);
        requireCanSend(actor, dialog);
        var receipt = receipt(actor, "SEND", dialogId, requestKey, "TEXT|" + text);
        if (receipt.resourceId().isPresent()) return getMessage(actor, receipt.resourceId().get());
        return append(actor, dialog, requestKey, receipt, text, null);
    }

    void checkVoiceAccess(long actor, long dialogId) {
        requireCanSend(actor, memberDialog(dialogId, actor));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Message sendVoice(long actor, long dialogId, String requestKey, ChatAudio.Decoded voice) {
        var dialog = lockDialog(dialogId, actor);
        requireCanSend(actor, dialog);
        var receipt = receipt(actor, "SEND", dialogId, requestKey, "VOICE|" + voice.inputDigest());
        if (receipt.resourceId().isPresent()) return getMessage(actor, receipt.resourceId().get());
        return append(actor, dialog, requestKey, receipt, null, voice);
    }

    byte[] voice(long actor, long messageId) {
        return jdbc.sql("""
                SELECT a.wav FROM im_voice_audio a JOIN im_message m ON m.id=a.message_id
                JOIN im_dialog_member dm ON dm.dialog_id=m.dialog_id
                WHERE a.message_id=:id AND dm.user_id=:actor AND
                """ + VISIBLE).param("actor", actor).param("id", messageId)
                .query((r, i) -> r.getBytes(1)).optional().orElseThrow(ApiException::notFound);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Done markVoicePlayed(long actor, long messageId) {
        var message = getMessage(actor, messageId);
        if (message.voicePlayed() == null) throw ApiException.notFound();
        lockDialog(id(message.dialogId()), actor);
        message = getMessage(actor, messageId);
        if (!message.voicePlayed()) {
            jdbc.sql("UPDATE im_voice_audio SET recipient_played=TRUE WHERE message_id=?").param(messageId).update();
            events.publishEvent(new Push(actor, Map.of("type", "voice.played", "dialogId", message.dialogId(),
                    "messageId", message.messageId())));
        }
        return new Done(true);
    }

    private void requireCanSend(long actor, Pair dialog) {
        if (!"ACTIVE".equals(dialog.status())) throw new ApiException(403, "NOT_FRIENDS", "仅好友可以发送消息");
        requireConsent(actor);
        requireConsent(dialog.peer(actor));
    }

    private Message append(long actor, Pair dialog, String requestKey, Receipt receipt, String text, ChatAudio.Decoded voice) {
        var seq = dialog.lastSeq().add(BigInteger.ONE);
        var msgId = insert("INSERT INTO im_message (dialog_id,seq,author_id,kind,text,duration_ms) VALUES (?,?,?,?,?,?)",
                dialog.id(), seq, actor, voice == null ? "TEXT" : "VOICE", text, voice == null ? null : voice.durationMs());
        if (voice != null) jdbc.sql("INSERT INTO im_voice_audio (message_id,wav) VALUES (?,?)").params(msgId, voice.wav()).update();
        jdbc.sql("UPDATE im_dialog SET last_seq=? WHERE id=?").params(seq, dialog.id()).update();
        saveReceipt(receipt, msgId);
        var message = getMessage(actor, msgId);
        events.publishEvent(new Push(actor, Map.of("type", "message.created", "message", message, "requestKey", requestKey)));
        long peer = dialog.peer(actor);
        events.publishEvent(new Push(peer, Map.of("type", "message.created", "message", voice == null ? message : getMessage(peer, msgId))));
        return message;
    }

    void appendCallCard(Pair dialog, long caller, long callId) {
        var next = dialog.lastSeq().add(BigInteger.ONE);
        var message = insert("INSERT INTO im_message (dialog_id,seq,author_id,kind,call_id) VALUES (?,?,?,'CALL',?)",
                dialog.id(), next, caller, callId);
        jdbc.sql("UPDATE im_dialog SET last_seq=? WHERE id=?").params(next, dialog.id()).update();
        changed(dialog.low(), dialog.high(), Map.of("type", "message.created", "message", getMessage(caller, message)));
    }

    private void requireConsent(long actor) {
        if (consent(actor).requiresReview()) throw new ApiException(403, "CONSENT_REQUIRED", "请先确认聊天条款");
    }

    private Optional<Pair> pair(long actor, long peer) {
        return jdbc.sql("SELECT * FROM im_dialog WHERE low_user_id=? AND high_user_id=?")
                .params(Math.min(actor, peer), Math.max(actor, peer)).query(ChatService::pairRow).optional();
    }

    Pair lockDialog(long dialogId, long actor) {
        return jdbc.sql("SELECT * FROM im_dialog WHERE id=? AND ? IN (low_user_id,high_user_id) FOR UPDATE")
                .params(dialogId, actor).query(ChatService::pairRow).optional().orElseThrow(ApiException::notFound);
    }

    Pair memberDialog(long dialogId, long actor) {
        return jdbc.sql("SELECT d.* FROM im_dialog d JOIN im_dialog_member dm ON dm.dialog_id=d.id WHERE d.id=? AND dm.user_id=?")
                .params(dialogId, actor).query(ChatService::pairRow).optional().orElseThrow(ApiException::notFound);
    }

    private Message latest(long actor, long dialog) {
        return jdbc.sql("SELECT " + MESSAGE_FIELDS + MESSAGE_FROM + "WHERE dialog_id=:dialog AND " + VISIBLE + " ORDER BY seq DESC LIMIT 1")
                .param("actor", actor).param("dialog", dialog).query(ChatService::message).optional().orElse(null);
    }

    private Invite inviteFor(Pair p) {
        return jdbc.sql(INVITES + " WHERE r.dialog_id=? AND r.request_no=?")
                .params(p.id(), p.requestNo()).query(ChatService::invite).single();
    }

    private Invite invite(long id) {
        return jdbc.sql(INVITES + " WHERE r.id=?").param(id).query(ChatService::invite).single();
    }

    Receipt receipt(long actor, String operation, long scope, String requestKey, String content) {
        UUID uuid;
        try {
            uuid = UUID.fromString(requestKey);
            if (!uuid.toString().equalsIgnoreCase(requestKey)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw ApiException.field("requestKey", "VALUE_INVALID", "请求键须为 UUID");
        }
        byte[] key = ByteBuffer.allocate(16).putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits()).array();
        byte[] fingerprint = hash(content);
        var resource = jdbc.sql("""
                SELECT fingerprint, resource_id FROM im_request_receipt
                WHERE actor_id=? AND operation=? AND scope_id=? AND request_key=? FOR UPDATE
                """).params(actor, operation, scope, key).query((r, i) -> {
            if (!MessageDigest.isEqual(fingerprint, r.getBytes("fingerprint"))) {
                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "请求键已用于不同内容");
            }
            return r.getLong("resource_id");
        }).optional();
        return new Receipt(actor, operation, scope, key, fingerprint, resource);
    }

    void saveReceipt(Receipt receipt, long id) {
        jdbc.sql("INSERT INTO im_request_receipt VALUES (?,?,?,?,?,?)")
                .params(receipt.actor(), receipt.operation(), receipt.scope(), receipt.key(), receipt.fingerprint(), id).update();
    }

    long insert(String sql, Object... params) {
        var key = new GeneratedKeyHolder();
        jdbc.sql(sql).params(params).update(key, "id");
        return key.getKey().longValue();
    }

    private void changed(long a, long b, Map<String, Object> frame) {
        events.publishEvent(new Push(a, frame));
        if (a != b) events.publishEvent(new Push(b, frame));
    }

    private long before(String scope, long actor, String cursor) {
        return cursors.decode(scope, Long.toString(actor), cursor).map(ChatService::id).orElse(Long.MAX_VALUE);
    }

    private <T> Page<T> page(String scope, long actor, List<T> rows, int limit, Function<T, String> key) {
        boolean more = rows.size() > limit;
        var items = List.copyOf(rows.subList(0, Math.min(limit, rows.size())));
        return new Page<>(items, more, more ? cursors.encode(scope, Long.toString(actor), key.apply(items.getLast())) : null);
    }

    private static int checkLimit(int limit) {
        if (limit < 1 || limit > 100) throw ApiException.field("limit", "VALUE_INVALID", "每页须为 1—100 条");
        return limit;
    }

    static BigInteger sequence(String value) {
        if (value == null || !value.matches("0|[1-9][0-9]{0,19}")) {
            throw ApiException.field("id", "VALUE_INVALID", "请输入无符号十进制整数");
        }
        var number = new BigInteger(value);
        if (number.compareTo(MAX_UNSIGNED) > 0) throw ApiException.field("id", "VALUE_INVALID", "整数超出允许范围");
        return number;
    }

    static long id(String value) {
        var number = sequence(value);
        if (number.signum() == 0) throw ApiException.field("id", "VALUE_INVALID", "编号须大于 0");
        if (number.bitLength() > 63) throw ApiException.notFound();
        return number.longValue();
    }

    static byte[] hash(String content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException state(String message) {
        return new ApiException(409, "INVALID_STATE", message);
    }

    private static Pair pairRow(ResultSet r, int i) throws SQLException {
        return new Pair(r.getLong("id"), r.getLong("low_user_id"), r.getLong("high_user_id"),
                r.getString("status"), r.getLong("request_no"), new BigInteger(r.getString("last_seq")));
    }

    private static Invite invite(ResultSet r, int i) throws SQLException {
        var status = r.getString("status");
        return new Invite(r.getString("id"), new UserView(r.getString("applicant_id"), r.getString("applicant_name")),
                new UserView(r.getString("recipient_id"), r.getString("recipient_name")), status,
                r.getTimestamp("created_at").toInstant(), "ACCEPTED".equals(status) ? r.getString("dialog_id") : null);
    }

    private static UserView peer(ResultSet r) throws SQLException {
        return new UserView(r.getString("peer_id"), r.getString("username"));
    }

    private static Message message(ResultSet r, int i) throws SQLException {
        return new Message(r.getString("id"), r.getString("dialog_id"), r.getString("seq"),
                r.getString("author_id"), r.getTimestamp("sent_at").toInstant(), r.getString("kind"),
                r.getString("text"), r.getObject("duration_ms", Integer.class), r.getString("call_id"),
                r.getObject("voice_played", Boolean.class));
    }

    record Push(long actor, Map<String, Object> frame) {}
    record FriendshipRemoved(long dialogId, long actor) {}
    record Pair(long id, long low, long high, String status, long requestNo, BigInteger lastSeq) {
        long peer(long actor) { return actor == low ? high : low; }
    }
    record Receipt(long actor, String operation, long scope, byte[] key, byte[] fingerprint, Optional<Long> resourceId) {}
    private record Scanned(String seq, Message message) {}
    private record DialogRow(String id, UserView peer, boolean active, String lastSeq, String readSeq, String peerReadSeq, int unread, String activity) {}
}
