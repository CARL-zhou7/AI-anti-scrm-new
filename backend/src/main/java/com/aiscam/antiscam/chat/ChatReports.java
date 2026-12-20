package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatAnalysisModels.*;

import com.aiscam.antiscam.chat.ChatSources.SourceRow;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Comparator;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ChatReports {
    private static final String NOTICE = """
            SELECT n.*,a.dialog_id,a.voice,a.policy_version,a.expires_at,r.expires_at AS report_expires
            FROM im_notice n JOIN ca_analysis a ON a.id=n.analysis_id
            LEFT JOIN ca_report r ON r.id=n.report_id
            WHERE n.recipient_id=:actor AND a.expires_at>NOW(3)
            AND (n.report_id IS NULL OR r.expires_at>NOW(3))
            """;
    private static final String APPROVED = """
            SELECT k.id,k.use_scope,k.title,k.summary,k.version,k.source_label,k.keywords
            FROM ca_knowledge k JOIN sys_user reviewer ON reviewer.id=k.approved_by AND reviewer.role='ADMIN'
            WHERE k.approved_at<=NOW(3) AND k.withdrawn_at IS NULL AND k.source_ref<>''
            """;
    private final JdbcClient jdbc;
    private final ChatService chat;
    private final ChatSources sources;
    private final ChatTranscripts transcripts;
    private final ChatProcessingConfig processing;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;
    private final SignedCursor cursors = new SignedCursor();

    ChatReports(JdbcClient jdbc, ChatService chat, ChatSources sources, ChatTranscripts transcripts,
                ChatProcessingConfig processing, ObjectMapper json, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.chat = chat;
        this.sources = sources;
        this.transcripts = transcripts;
        this.processing = processing;
        this.json = json;
        this.events = events;
    }

    List<ChatRiskModel.Context> context(List<ChatRiskModel.Line> lines) {
        var material = lines.stream().map(ChatRiskModel.Line::text).toList();
        return jdbc.sql(APPROVED + " AND k.use_scope='EXPLANATION' ORDER BY k.approved_at DESC,k.id DESC LIMIT 400")
                .query(ChatReports::knowledge).list().stream()
                .map(entry -> new Hit(entry, matchingWords(entry, material)))
                .filter(hit -> hit.score() > 0).sorted(Comparator.comparingLong(Hit::score).reversed()).limit(3)
                .map(hit -> new ChatRiskModel.Context(hit.knowledge().title(), hit.knowledge().summary())).toList();
    }

    private static long matchingWords(Knowledge entry, List<String> material) {
        return java.util.Arrays.stream(entry.keywords().split("[,，]")).map(String::strip)
                .filter(word -> word.length() >= 2).distinct()
                .filter(word -> material.stream().anyMatch(line -> line.contains(word))).count();
    }

    void publish(ChatAnalysis.Row row, ChatService.Pair pair, List<SourceRow> entries, ChatRiskModel.Result result) {
        long actor = row.actor();
        if (!"TARGETED".equals(result.outcome())) {
            notice(actor, row.id(), result.outcome(), null);
            return;
        }
        long target = "A".equals(result.alias()) ? pair.low() : pair.high();
        if (!visible(target, row.id(), pair.id(), row.voice(), row.policy())) {
            notice(actor, row.id(), "UNCERTAIN", null);
            return;
        }
        var material = entries.stream().filter(entry -> !entry.voice() || entry.callId() != null)
                .map(SourceRow::text).filter(java.util.Objects::nonNull).toList();
        List<Long> knowledge = jdbc.sql(APPROVED + " AND k.risk_type=? ORDER BY k.approved_at DESC,k.id DESC LIMIT 30")
                .param(result.risk().name()).query(ChatReports::knowledge).list().stream()
                .filter(entry -> matchingWords(entry, material) > 0).limit(5).map(Knowledge::id).toList();
        var stored = new Stored(result, row.partial(), row.gaps(), knowledge);
        var selection = entries.stream().map(SourceRow::id).toList();
        var key = HexFormat.of().formatHex(ChatService.hash(
                row.dialog() + "|" + row.call() + "|" + selection + "|" + processing.policyVersion() + "|" + processing.model().model()
                        + "|" + ChatRiskModel.RULE_VERSION + "|" + encode(stored)));
        var previous = jdbc.sql("""
                SELECT id,expires_at>NOW(3) AS valid FROM ca_report WHERE recipient_id=? AND dedup_key=?
                """).params(target, key).query((r, i) -> new Existing(r.getLong(1), r.getBoolean(2))).optional();
        if (previous.isEmpty() || !previous.orElseThrow().valid()) {
            previous.ifPresent(old -> jdbc.sql("DELETE FROM ca_report WHERE id=?").param(old.id()).update());
            long report = chat.insert("""
                    INSERT INTO ca_report (analysis_id,recipient_id,dedup_key,result,expires_at)
                    VALUES (?,?,?,?,?)
                    """, row.id(), target, key, encode(stored), row.expiresAt());
            notice(target, row.id(), "RISK", report);
        }
        if (target != actor) notice(actor, row.id(), "RECEIPT", null);
    }

    NoticePage notices(long actor, int limit, String cursor) {
        if (limit < 1 || limit > 100) throw ApiException.field("limit", "VALUE_INVALID", "每页须为 1—100 条");
        long until = cursors.decode("im-notice", Long.toString(actor), cursor).map(ChatService::id).orElse(Long.MAX_VALUE);
        var all = jdbc.sql(NOTICE + " ORDER BY n.id DESC").param("actor", actor).query(ChatReports::noticeRow).list();
        var items = new ArrayList<Notice>();
        int unread = 0;
        for (var item : all) {
            if (!visible(actor, item.analysis(), item.dialog(), item.voice(), item.policy())) continue;
            if (!item.read()) unread++;
            if (item.id() < until && items.size() <= limit) items.add(noticeView(item));
        }
        boolean more = items.size() > limit;
        if (more) items.removeLast();
        var next = more ? cursors.encode("im-notice", Long.toString(actor), items.getLast().noticeId()) : null;
        return new NoticePage(List.copyOf(items), more, next, unread);
    }

    @Transactional
    ChatModels.Done read(long actor, long notice) {
        var row = jdbc.sql(NOTICE + " AND n.id=:notice").param("actor", actor).param("notice", notice)
                .query(ChatReports::noticeRow).optional().orElseThrow(ApiException::notFound);
        if (!visible(actor, row.analysis(), row.dialog(), row.voice(), row.policy())) throw ApiException.notFound();
        if (jdbc.sql("UPDATE im_notice SET read_at=NOW(3) WHERE id=? AND recipient_id=? AND read_at IS NULL")
                .params(notice, actor).update() != 0) push(actor);
        return new ChatModels.Done(true);
    }

    Report report(long actor, long id) {
        var row = jdbc.sql("""
                SELECT r.*,a.dialog_id,a.voice,a.policy_version
                FROM ca_report r JOIN ca_analysis a ON a.id=r.analysis_id
                WHERE r.id=? AND r.recipient_id=? AND r.expires_at>NOW(3) AND a.expires_at>NOW(3)
                """).params(id, actor).query((r, i) -> new ReportRow(r.getLong("analysis_id"), r.getLong("dialog_id"),
                        r.getBoolean("voice"), r.getString("policy_version"), r.getString("result"),
                        r.getTimestamp("created_at").toInstant(), r.getTimestamp("expires_at").toInstant()))
                .optional().orElseThrow(ApiException::notFound);
        if (!visible(actor, row.analysis(), row.dialog(), row.voice(), row.policy())) throw ApiException.notFound();
        var entries = sources.frozen(row.analysis(), actor);
        var stored = decode(row.data());
        boolean call = entries.getFirst().callId() != null;
        var evidence = stored.result().evidence().stream().map(item -> evidence(actor, item, call)).toList();
        var knowledge = stored.knowledge().isEmpty() ? List.<Knowledge>of() :
                jdbc.sql(APPROVED + " AND k.id IN (:ids) ORDER BY k.id").param("ids", stored.knowledge())
                        .query(ChatReports::knowledge).list();
        var citations = knowledge.stream().filter(k -> "EXPLANATION".equals(k.scope()))
                .map(k -> new Citation(k.title(), k.summary(), k.version(), k.source())).toList();
        var recommendations = new ArrayList<Recommendation>();
        knowledge.stream().filter(k -> "CASE".equals(k.scope())).forEach(k ->
                recommendations.add(new Recommendation("CASE", k.title(), k.summary(), null, null)));
        var result = stored.result();
        if (result.risk() != ChatRiskModel.Risk.OTHER) {
            jdbc.sql("SELECT name FROM fraud_scenario WHERE scenario_code=?").param(result.risk().name())
                    .query(String.class).optional().ifPresent(title ->
                            recommendations.add(new Recommendation("TRAINING", title, null, result.risk().name(), "/configuration")));
        }
        return new Report(Long.toString(id), call ? Source.CALL : Source.MESSAGES, ChatAnalysis.earliest(entries), row.created(), row.expires(),
                result.risk().name(), result.score() >= 60 ? "HIGH" : "MEDIUM", result.score(), result.peak(),
                "证据表明这段交流存在现实风险，请先暂停相关操作。", stored.partial(), stored.gaps(),
                evidence.stream().map(Evidence::explanation).distinct().toList(), evidence, result.points(),
                List.of("先暂停付款或提供验证码。", "通过你已知的官方渠道自行核实。"), citations, recommendations);
    }

    private Evidence evidence(long actor, ChatRiskModel.RawEvidence item, boolean call) {
        var source = call ? sources.slice(item.messageId(), actor) : sources.message(item.messageId(), actor);
        String text = source.text();
        if (item.utteranceId() != null && !call) {
            var transcript = transcripts.forMessage(source.id()).orElseThrow(ApiException::notFound);
            if (transcript.id() != item.utteranceId() || !"READY".equals(transcript.status())) throw ApiException.notFound();
            text = transcript.text();
        }
        if (text == null || text.codePointCount(0, text.length()) < item.quoteEnd()) throw ApiException.notFound();
        var quote = text.substring(text.offsetByCodePoints(0, item.quoteStart()), text.offsetByCodePoints(0, item.quoteEnd()));
        return new Evidence(Long.toString(source.author()), quote, item.quoteStart(), item.quoteEnd(), item.signal().name(),
                item.signal().description, source.kind(), call ? null : Long.toString(source.id()),
                item.utteranceId() == null ? null : item.utteranceId().toString(),
                source.voice() ? call ? source.startMs() : 0 : null,
                source.voice() ? (call ? source.startMs() : 0) + source.duration() : null,
                call ? source.callId().toString() : null);
    }

    private boolean visible(long actor, long analysis, long dialog, boolean voice, String policy) {
        if (!processing.policyVersion().equals(policy)) return false;
        try {
            var pair = chat.memberDialog(dialog, actor);
            var rows = sources.frozen(analysis, actor);
            int total = sources.frozenCount(analysis);
            if (rows.isEmpty() || rows.size() != total) return false;
            if (rows.getFirst().callId() != null) sources.authorizeCall(pair, rows.getFirst().callId(), actor);
            else sources.authorize(pair, ChatAnalysis.earliest(rows), true, voice);
            return true;
        } catch (ApiException e) {
            return false;
        }
    }

    private void notice(long recipient, long analysis, String kind, Long report) {
        long noticeId = chat.insert("INSERT INTO im_notice (recipient_id,analysis_id,kind,report_id) VALUES (?,?,?,?)",
                recipient, analysis, kind, report);
        events.publishEvent(new ChatService.Push(recipient, Map.of("type", "notice.changed", "noticeId", Long.toString(noticeId))));
    }

    private void push(long recipient) {
        events.publishEvent(new ChatService.Push(recipient, Map.of("type", "notice.changed")));
    }

    private static Notice noticeView(NoticeRow row) {
        var summary = switch (row.kind()) {
            case "RISK" -> "有一份仅你可见的风险提醒";
            case "CLEAR" -> "本次选区未发现明确的现实风险信号";
            case "UNCERTAIN" -> "证据不足，请独立核实相关情况";
            default -> "你发起的分析已处理";
        };
        return new Notice(Long.toString(row.id()), row.created(), row.expires(), row.read(), summary, row.kind(),
                row.report() == null ? null : row.report().toString());
    }

    private static NoticeRow noticeRow(ResultSet r, int i) throws SQLException {
        return new NoticeRow(r.getLong("id"), r.getLong("analysis_id"), r.getLong("dialog_id"), r.getBoolean("voice"),
                r.getString("policy_version"), r.getString("kind"), r.getObject("report_id", Long.class),
                r.getTimestamp("read_at") != null, r.getTimestamp("created_at").toInstant(),
                r.getTimestamp("expires_at").toInstant());
    }

    private static Knowledge knowledge(ResultSet r, int i) throws SQLException {
        return new Knowledge(r.getLong("id"), r.getString("use_scope"), r.getString("title"), r.getString("summary"),
                r.getString("version"), r.getString("source_label"), r.getString("keywords"));
    }

    private String encode(Object data) {
        try { return json.writeValueAsString(data); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot store risk report", e); }
    }

    private Stored decode(String data) {
        try { return json.readValue(data, Stored.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot read risk report", e); }
    }

    private record ReportRow(long analysis, long dialog, boolean voice, String policy, String data, Instant created, Instant expires) {}
    private record NoticeRow(long id, long analysis, long dialog, boolean voice, String policy, String kind, Long report,
                             boolean read, Instant created, Instant expires) {}
    private record Existing(long id, boolean valid) {}
    private record Stored(ChatRiskModel.Result result, boolean partial, List<Gap> gaps, List<Long> knowledge) {}
    private record Knowledge(long id, String scope, String title, String summary, String version, String source, String keywords) {}
    private record Hit(Knowledge knowledge, long score) {}
}
