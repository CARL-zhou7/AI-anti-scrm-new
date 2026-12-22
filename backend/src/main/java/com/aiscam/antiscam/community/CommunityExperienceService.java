package com.aiscam.antiscam.community;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.simulation.domain.SimulationMode;
import com.aiscam.antiscam.simulation.service.ReverseEducation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The approved community revision is the playable version. Suspension also removes it from the catalog. */
@Service
public class CommunityExperienceService {
    private static final String PLAYABLE = """
            SELECT r.id, r.branch_id, b.topic_id, c.category, r.text, s.id AS scenario_id,
                JSON_LENGTH(r.modes_json)=0 AS fact_only,
                JSON_CONTAINS(r.modes_json, '"WATCH"') AS watch_mode,
                JSON_CONTAINS(r.modes_json, '"REVERSE"') AS reverse_mode,
                s.watch_enabled, s.reverse_enabled,
                COALESCE(IF(c.approved_title_version_id=c.source_version_id,c.approved_title,NULL),c.category) AS title,
                b.parent_revision_id IS NOT NULL AS forked, b.name AS branch_name,
                c.category IN ('TASK_REBATE','刷单返利诈骗','FAKE_INVESTMENT','虚假投资理财诈骗',
                    'IMPERSONATION_LOAN','冒充亲友借款诈骗') AS compatible
            FROM community_revision r JOIN community_branch b ON b.id=r.branch_id
            JOIN community_case c ON c.topic_id=b.topic_id
            JOIN fraud_scenario s ON s.scenario_code=CASE
                WHEN c.category IN ('TASK_REBATE','刷单返利诈骗') THEN 'TASK_REBATE'
                WHEN c.category IN ('FAKE_INVESTMENT','虚假投资理财诈骗') THEN 'FAKE_INVESTMENT'
                ELSE 'IMPERSONATION_LOAN' END
            WHERE b.status='ACTIVE' AND c.status='VISIBLE' AND s.deleted_at IS NULL
                AND EXISTS (SELECT 1 FROM community_review_binding w
                    WHERE w.result_revision_id=r.id AND w.application_status='APPLIED')
            """;

    private final JdbcTemplate jdbc;

    public CommunityExperienceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Experience(String id, String topicId, String scenarioId, String title, String introduction,
                             List<SimulationMode> modes) {}
    public record Scene(Experience experience, String reference) {}
    private record Version(String branchId, Scene scene) {}
    private record BranchMode(String branchId, SimulationMode mode) {}

    @Transactional(readOnly = true)
    public List<Experience> catalog(Long topic) {
        var versions = topic == null
                ? jdbc.query(PLAYABLE + " ORDER BY r.id DESC", CommunityExperienceService::version)
                : jdbc.query(PLAYABLE + " AND b.topic_id=? ORDER BY r.id DESC", CommunityExperienceService::version, topic);
        var seen = new HashSet<BranchMode>();
        var result = new ArrayList<Experience>();
        for (Version version : versions) {
            if (version == null) continue;
            Experience item = version.scene().experience();
            var modes = item.modes().stream().filter(mode -> seen.add(new BranchMode(version.branchId(), mode))).toList();
            if (!modes.isEmpty()) result.add(new Experience(item.id(), item.topicId(), item.scenarioId(),
                    item.title(), item.introduction(), modes));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Experience get(long revisionId) {
        return resolve(revisionId, false).experience();
    }

    public Scene forStart(String revisionId, long scenario, SimulationMode mode) {
        Scene scene = resolve(CommunityService.parseId(revisionId), true);
        if (!scene.experience().scenarioId().equals(Long.toString(scenario)) || !scene.experience().modes().contains(mode)) {
            throw new ApiException(422, "VALIDATION_FAILED", "当前玩法与这条社区案例不匹配，请返回重新选择");
        }
        return scene;
    }

    private Scene resolve(long revisionId, boolean lock) {
        return jdbc.query(PLAYABLE + " AND r.id=?" + (lock ? " FOR SHARE" : ""), CommunityExperienceService::version, revisionId)
                .stream().filter(Objects::nonNull).map(Version::scene).findFirst()
                .orElseThrow(() -> new ApiException(404, "EXPERIENCE_UNAVAILABLE", "这条社区案例暂不可体验，请返回选择其他案例"));
    }

    private static Version version(ResultSet rs, int row) throws SQLException {
        var content = CommunityRedactor.sanitize(rs.getString("text"));
        if (!content.safe()) return null;
        boolean factOnly = rs.getBoolean("fact_only");
        var modes = new ArrayList<SimulationMode>(2);
        if (rs.getBoolean("watch_enabled") && rs.getBoolean("compatible")
                && (factOnly || rs.getBoolean("watch_mode"))) modes.add(SimulationMode.WATCH);
        if (rs.getBoolean("reverse_enabled") && (factOnly || rs.getBoolean("reverse_mode"))) modes.add(SimulationMode.REVERSE);
        if (modes.isEmpty()) return null;
        String caseTitle = rs.getString("title");
        if (caseTitle.equals(rs.getString("category"))) {
            caseTitle = switch (caseTitle) {
                case "TASK_REBATE" -> "刷单返利";
                case "FAKE_INVESTMENT" -> "虚假投资理财";
                case "IMPERSONATION_LOAN" -> "冒充亲友借款";
                default -> caseTitle;
            };
            caseTitle += " · 案例 #" + rs.getString("topic_id");
        }
        String title = publicText(caseTitle, "社区案例 " + rs.getString("topic_id"), 80);
        if (rs.getBoolean("forked")) title += " · " + publicText(rs.getString("branch_name"), "案例分支", 40);
        String firstLine = content.text().strip().split("[。！？\\r\\n]", 2)[0];
        String introduction = publicText(firstLine, "根据志愿者社区采纳的案例开展反诈演练。", 120);
        var experience = new Experience(rs.getString("id"), rs.getString("topic_id"), rs.getString("scenario_id"),
                title, introduction, List.copyOf(modes));
        return new Version(rs.getString("branch_id"), new Scene(experience, clip(content.text(), 1600)));
    }

    private static String publicText(String value, String fallback, int limit) {
        var safe = CommunityRedactor.sanitize(value);
        return safe.safe() && ReverseEducation.safeText(safe.text()) ? clip(safe.text(), limit) : fallback;
    }

    private static String clip(String text, int limit) {
        return text.codePointCount(0, text.length()) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }
}
