package com.aiscam.antiscam.history.service;

import static com.aiscam.antiscam.video.service.PersonalVideoAccess.LIVE_SHARE;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import com.aiscam.antiscam.content.page.PageQuery;
import com.aiscam.antiscam.history.web.dto.HistoryViews.HistoryDetail;
import com.aiscam.antiscam.video.service.PersonalAssetLifecycle;
import com.aiscam.antiscam.video.service.PersonalAssetLifecycle.Trash;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Function;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PersonalActivityService {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Activity(Kind kind, String targetId, String title, Instant at, String mode, int contractVersion,
            String status, String topicId, String caseTitle, String caseCategory) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Page<T>(List<T> items, String nextCursor) {}
    public enum Kind { WATCH, REVERSE, REPORT, VIDEO, FAVORITE, FOOTPRINT, CONTRIBUTION, REVIEW, BRANCH }

    private static final String SESSION_LIST = """
            SELECT s.id, s.mode AS target_type, %s AS activity_at,
              COALESCE(s.scenario_snapshot->>'$.name', IF(s.mode = 'REVERSE', '反向演练', '观看会话')) AS title,
              IF(s.mode = 'REVERSE', s.status, NULL) AS session_status
            FROM simulation_session s %s WHERE s.user_id = :owner AND s.deleted_at IS NULL
            """;
    private static final String VIDEO_LIST = """
            SELECT v.id, 'VIDEO' AS target_type, %s AS activity_at,
              CASE WHEN v.owner_id = :owner THEN COALESCE(s.scenario_snapshot->>'$.name', v.label)
                ELSE v.label END AS title, NULL AS session_status
            FROM teaching_video v JOIN simulation_session s ON s.id = v.session_id AND s.user_id = v.owner_id
            %s WHERE v.deleted_at IS NULL AND s.deleted_at IS NULL AND s.mode = 'WATCH' AND (%s)
            """;
    private static final String WATCH_FOOTPRINT = SESSION_LIST.formatted("f.last_viewed_at", """
            JOIN view_footprint f ON f.target_id = s.id AND f.user_id = s.user_id AND f.target_kind = 'WATCH'
            """) + " AND s.mode = 'WATCH'";
    private static final String RECENT_FOOTPRINT = " AND f.last_viewed_at > TIMESTAMPADD(HOUR, -72, UTC_TIMESTAMP(3))";
    private static final String VIDEO_FOOTPRINT = VIDEO_LIST.formatted("f.last_viewed_at", """
            JOIN view_footprint f ON f.target_id = v.id AND f.user_id = :owner AND f.target_kind = 'VIDEO'
            LEFT JOIN video_share sh ON sh.id = f.share_id
            """, "v.owner_id = :owner OR " + LIVE_SHARE);
    private static final String SESSION_TRASH = """
            SELECT id, 'SESSION' AS target_type, deleted_at AS activity_at, purge_at
            FROM simulation_session WHERE user_id = :owner AND deleted_at IS NOT NULL AND purge_at > UTC_TIMESTAMP(3)
            """;
    private static final String VIDEO_TRASH = """
            SELECT v.id, 'VIDEO' AS target_type, v.deleted_at AS activity_at, v.purge_at
            FROM teaching_video v JOIN simulation_session s ON s.id = v.session_id AND s.user_id = v.owner_id
            WHERE v.owner_id = :owner AND v.deleted_at IS NOT NULL AND v.purge_at > UTC_TIMESTAMP(3)
              AND v.deletion_batch IS NOT NULL AND s.deleted_at IS NULL AND s.mode = 'WATCH'
            """;

    private final SignedCursor cursors = new SignedCursor();
    private final NamedParameterJdbcTemplate jdbc;
    private final HistoryService history;

    public PersonalActivityService(NamedParameterJdbcTemplate jdbc, HistoryService history) {
        this.jdbc = jdbc;
        this.history = history;
    }

    public Page<Activity> list(long owner, Kind kind, String cursor, int limit) {
        String sql = switch (kind) {
            case WATCH, REVERSE -> SESSION_LIST.formatted("s.started_at", "") + " AND s.mode = :mode";
            case REPORT -> SESSION_LIST.formatted("r.updated_at", "JOIN simulation_report r ON r.session_id = s.id");
            case VIDEO -> VIDEO_LIST.formatted("v.created_at", "", "v.owner_id = :owner");
            case FAVORITE -> VIDEO_LIST.formatted("f.created_at", """
                    JOIN video_favorite f ON f.target_id = v.id AND f.user_id = :owner
                    LEFT JOIN video_share sh ON sh.id = f.share_id
                    """, "v.owner_id = :owner OR " + LIVE_SHARE);
            case FOOTPRINT -> WATCH_FOOTPRINT + RECENT_FOOTPRINT + " UNION ALL " + VIDEO_FOOTPRINT + RECENT_FOOTPRINT;
            case CONTRIBUTION -> """
                    SELECT c.id, 'CONTRIBUTION' AS target_type, c.created_at AS activity_at,
                        COALESCE(p.metadata_json->>'$.title', CONCAT('提议 #',c.id)) AS title,
                        c.status AS session_status, c.topic_id,
                        CASE WHEN cc.approved_title_version_id=cc.source_version_id THEN cc.approved_title END AS case_title,
                        cc.category AS case_category
                    FROM community_contribution c LEFT JOIN community_contribution_context p ON p.contribution_id=c.id
                    LEFT JOIN community_case cc ON cc.topic_id=c.topic_id AND cc.status='VISIBLE'
                    WHERE c.author_id=:owner
                    """;
            case REVIEW -> """
                    SELECT r.id, 'REVIEW' AS target_type, v.cast_at AS activity_at,
                        CONCAT('评议 #',r.id,' · ',IF(v.position='FOR','赞成','反对')) AS title,
                        r.status AS session_status, cv.topic_id,
                        CASE WHEN cc.approved_title_version_id=cc.source_version_id THEN cc.approved_title END AS case_title,
                        cc.category AS case_category
                    FROM review_vote v JOIN review_item r ON r.id=v.review_id JOIN case_version cv ON cv.id=r.case_version_id
                    LEFT JOIN community_case cc ON cc.topic_id=cv.topic_id AND cc.status='VISIBLE'
                    WHERE v.voter_id=:owner AND v.invalidated_at IS NULL
                    """;
            case BRANCH -> """
                    SELECT b.id, 'BRANCH' AS target_type, b.created_at AS activity_at, b.name AS title,
                        b.status AS session_status, b.topic_id,
                        CASE WHEN cc.approved_title_version_id=cc.source_version_id THEN cc.approved_title END AS case_title,
                        cc.category AS case_category
                    FROM community_branch b
                    LEFT JOIN community_case cc ON cc.topic_id=b.topic_id AND cc.status='VISIBLE'
                    WHERE b.created_by=:owner OR EXISTS (
                        SELECT 1 FROM community_revision r JOIN review_item w ON w.id=r.review_id
                        JOIN proposal_contribution pc ON pc.proposal_id=w.proposal_id
                        JOIN community_contribution c ON c.id=pc.contribution_id
                        WHERE r.branch_id=b.id AND c.author_id=:owner)
                    """;
        };
        var query = pageQuery(owner, kind.name(), cursor, limit);
        if (kind == Kind.WATCH || kind == Kind.REVERSE) query.addValue("mode", kind.name());
        boolean community = kind == Kind.CONTRIBUTION || kind == Kind.BRANCH || kind == Kind.REVIEW;
        return page(owner, kind.name(), sql, query, limit, (rs, row) -> {
            String type = rs.getString("target_type");
            return new Activity(kind, rs.getString("id"), rs.getString("title"), time(rs, "activity_at"),
                    community || "VIDEO".equals(type) ? null : type, "WATCH".equals(type) ? 3 : 4,
                    rs.getString("session_status"), community ? rs.getString("topic_id") : null,
                    community ? rs.getString("case_title") : null, community ? rs.getString("case_category") : null);
        }, item -> new Key(item.at(), item.targetId(), community ? kind.name() : item.mode() == null ? "VIDEO" : item.mode()));
    }

    public Page<Trash> trash(long owner, PersonalAssetLifecycle.Kind kind,
            String cursor, int limit) {
        String filter = kind == null ? "TRASH" : "TRASH:" + kind;
        String sql = kind == null ? SESSION_TRASH + " UNION ALL " + VIDEO_TRASH
                : switch (kind) {
                    case SESSION -> SESSION_TRASH;
                    case VIDEO -> VIDEO_TRASH;
                };
        return page(owner, filter, sql, pageQuery(owner, filter, cursor, limit), limit,
                (rs, row) -> new Trash(PersonalAssetLifecycle.Kind.valueOf(rs.getString("target_type")),
                        rs.getString("id"), time(rs, "activity_at"),
                        time(rs, "purge_at")), item -> new Key(item.deletedAt(), item.targetId(), item.kind().name()));
    }

    private MapSqlParameterSource pageQuery(long owner, String scope, String cursor, int limit) {
        if (limit < 1 || limit > 100) throw new ApiException(400, "INVALID_REQUEST", "分页大小须为1至100");
        var args = new MapSqlParameterSource("owner", owner).addValue("size", limit + 1);
        if (cursor != null) {
            var key = cursors.decode(scope, Long.toString(owner), cursor)
                    .orElseThrow(ApiException::invalidCursor).split(":");
            args.addValue("before", LocalDateTime.ofInstant(Instant.ofEpochMilli(Long.parseLong(key[0])), ZoneOffset.UTC));
            args.addValue("id", Long.parseLong(key[1]));
            args.addValue("type", key[2]);
        }
        return args;
    }

    private <T> Page<T> page(long owner, String scope, String sql, MapSqlParameterSource args, int limit,
            RowMapper<T> mapper, Function<T, Key> keyOf) {
        String before = args.hasValue("before") ? "WHERE (activity_at, id, target_type) < (:before, :id, :type)" : "";
        var rows = jdbc.query("""
                SELECT * FROM (%s) entries %s ORDER BY activity_at DESC, id DESC, target_type DESC LIMIT :size
                """.formatted(sql, before), args, mapper);
        if (rows.size() <= limit) return new Page<>(rows, null);
        var key = keyOf.apply(rows.get(limit - 1));
        return new Page<>(rows.subList(0, limit), cursors.encode(scope, Long.toString(owner),
                key.at().toEpochMilli() + ":" + key.id() + ":" + key.type()));
    }

    private record Key(Instant at, String id, String type) {}

    private static Instant time(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public HistoryDetail openWatch(long owner, String id) {
        var args = new MapSqlParameterSource("owner", owner).addValue("id", PageQuery.id(id));
        if (jdbc.queryForList("""
                SELECT id FROM simulation_session WHERE user_id = :owner AND id = :id AND deleted_at IS NULL
                  AND mode = 'WATCH' FOR UPDATE
                """, args).isEmpty()) throw ApiException.notFound();
        var detail = history.detail(owner, id, false);
        jdbc.update("""
                INSERT INTO view_footprint(user_id, target_kind, target_id, last_viewed_at)
                VALUES (:owner, 'WATCH', :id, UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE last_viewed_at = GREATEST(last_viewed_at, UTC_TIMESTAMP(3))
                """, args);
        return detail;
    }
}
