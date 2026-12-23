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
    private static final String ADMITTED_PREFIX = "admitted:";
    private static final String SCENARIO_JOIN = """
            JOIN fraud_scenario s ON s.scenario_code=CASE
                WHEN c.category IN ('TASK_REBATE','刷单返利诈骗') THEN 'TASK_REBATE'
                WHEN c.category IN ('FAKE_INVESTMENT','虚假投资理财诈骗') THEN 'FAKE_INVESTMENT'
                ELSE 'IMPERSONATION_LOAN' END
            """;
    private static final String CASE_FIELDS = """
            b.topic_id, c.category, s.id AS scenario_id, s.watch_enabled, s.reverse_enabled,
            COALESCE(IF(c.approved_title_version_id=c.source_version_id,c.approved_title,NULL),c.category) AS title,
            c.category IN ('TASK_REBATE','刷单返利诈骗','FAKE_INVESTMENT','虚假投资理财诈骗',
                'IMPERSONATION_LOAN','冒充亲友借款诈骗') AS compatible
            """;
    private static final String PLAYABLE = """
            SELECT r.id, r.branch_id, r.text,
                JSON_LENGTH(r.modes_json)=0 AS fact_only,
                JSON_CONTAINS(r.modes_json, '"WATCH"') AS watch_mode,
                JSON_CONTAINS(r.modes_json, '"REVERSE"') AS reverse_mode,
                b.watch_enabled AS branch_watch_enabled, b.reverse_enabled AS branch_reverse_enabled,
                b.parent_revision_id IS NOT NULL AS forked, b.name AS branch_name,
            """ + CASE_FIELDS + """
            FROM community_revision r JOIN community_branch b ON b.id=r.branch_id
            JOIN community_case c ON c.topic_id=b.topic_id
            """ + SCENARIO_JOIN + """
            WHERE b.status='ACTIVE' AND c.status='VISIBLE' AND s.deleted_at IS NULL
                AND EXISTS (SELECT 1 FROM community_review_binding w
                    WHERE w.result_revision_id=r.id AND w.application_status='APPLIED')
            """;
    private static final String ADMITTED = """
            SELECT CONCAT('admitted:', c.source_version_id) AS id, b.id AS branch_id, c.redacted_text AS text,
                TRUE AS fact_only, FALSE AS watch_mode, FALSE AS reverse_mode,
                b.watch_enabled AS branch_watch_enabled, b.reverse_enabled AS branch_reverse_enabled,
                FALSE AS forked, b.name AS branch_name,
            """ + CASE_FIELDS + """
            FROM community_case c JOIN community_branch b ON b.main_topic_id=c.topic_id
            """ + SCENARIO_JOIN + """
            WHERE c.status='VISIBLE' AND b.status='DRAFT' AND s.deleted_at IS NULL
                AND NOT EXISTS (SELECT 1 FROM community_revision r
                    JOIN community_branch rb ON rb.id=r.branch_id WHERE rb.topic_id=c.topic_id)
            """;

    private final JdbcTemplate jdbc;

    public CommunityExperienceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Experience(String id, String topicId, String scenarioId, String title, String introduction,
                             List<SimulationMode> modes) {}
    public record Scene(Experience experience, String reference) {}
    public record ManagedExperience(String branchId, String topicId, String title, String introduction,
                                    List<SimulationMode> approvedModes, List<SimulationMode> enabledModes) {}
    private record Version(String branchId, Scene scene, List<SimulationMode> approved,
                           List<SimulationMode> enabled) {}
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
    public List<Experience> demoCatalog(Long topic) {
        var result = catalog(topic);
        String ordering = " ORDER BY c.source_version_id DESC";
        var admitted = topic == null ? jdbc.query(ADMITTED + ordering, CommunityExperienceService::version)
                : jdbc.query(ADMITTED + " AND c.topic_id=?" + ordering, CommunityExperienceService::version, topic);
        admitted.stream().filter(Objects::nonNull).map(version -> version.scene().experience())
                .filter(item -> !item.modes().isEmpty()).forEach(result::add);
        return result;
    }

    @Transactional(readOnly = true)
    public List<ManagedExperience> managedCatalog() {
        return managedCatalog(null);
    }

    private List<ManagedExperience> managedCatalog(Long branchId) {
        String ordering = " ORDER BY r.id DESC";
        var versions = branchId == null ? jdbc.query(PLAYABLE + ordering, CommunityExperienceService::version)
                : jdbc.query(PLAYABLE + " AND b.id=?" + ordering, CommunityExperienceService::version, branchId);
        var branches = new java.util.LinkedHashMap<String, ManagedExperience>();
        for (Version version : versions) {
            if (version == null || version.approved().isEmpty()) continue;
            ManagedExperience managed = branches.computeIfAbsent(version.branchId(), id -> {
                Experience item = version.scene().experience();
                return new ManagedExperience(id, item.topicId(), item.title(), item.introduction(),
                        new ArrayList<>(), new ArrayList<>());
            });
            version.approved().forEach(mode -> {
                if (!managed.approvedModes().contains(mode)) managed.approvedModes().add(mode);
            });
            version.enabled().forEach(mode -> {
                if (!managed.enabledModes().contains(mode)) managed.enabledModes().add(mode);
            });
        }
        return List.copyOf(branches.values());
    }

    @Transactional
    public ManagedExperience setMode(long branchId, SimulationMode mode, boolean enabled) {
        jdbc.queryForList("SELECT id FROM community_branch WHERE id=? FOR UPDATE", branchId);
        var item = managedCatalog(branchId).stream().findFirst().orElseThrow(ApiException::notFound);
        if (!item.approvedModes().contains(mode)) {
            throw new ApiException(422, "VALIDATION_FAILED", "该社区场景尚未通过此演绎模式的评议");
        }
        String sql = mode == SimulationMode.WATCH
                ? "UPDATE community_branch SET watch_enabled=? WHERE id=?"
                : "UPDATE community_branch SET reverse_enabled=? WHERE id=?";
        jdbc.update(sql, enabled, branchId);
        return managedCatalog(branchId).getFirst();
    }

    @Transactional(readOnly = true)
    public Experience get(long revisionId) {
        return resolve(revisionId, false).experience();
    }

    @Transactional(readOnly = true)
    public Experience getDemo(String id) {
        return resolveDemo(id, false).experience();
    }

    public Scene forStart(String id, long scenario, SimulationMode mode, boolean adminTest) {
        Scene scene = adminTest ? resolveDemo(id, true) : resolve(CommunityService.parseId(id), true);
        if (!scene.experience().scenarioId().equals(Long.toString(scenario)) || !scene.experience().modes().contains(mode)) {
            throw new ApiException(422, "VALIDATION_FAILED", "当前玩法与这条社区案例不匹配，请返回重新选择");
        }
        return scene;
    }

    private Scene resolve(long revisionId, boolean lock) {
        return resolve(PLAYABLE + " AND r.id=?", revisionId, lock);
    }

    private Scene resolveDemo(String id, boolean lock) {
        if (!id.startsWith(ADMITTED_PREFIX)) return resolve(CommunityService.parseId(id), lock);
        return resolve(ADMITTED + " AND c.source_version_id=?",
                CommunityService.parseId(id.substring(ADMITTED_PREFIX.length())), lock);
    }

    private Scene resolve(String sql, long id, boolean lock) {
        return jdbc.query(sql + (lock ? " FOR SHARE" : ""), CommunityExperienceService::version, id)
                .stream().filter(Objects::nonNull).map(Version::scene).filter(scene -> !scene.experience().modes().isEmpty()).findFirst()
                .orElseThrow(() -> new ApiException(404, "EXPERIENCE_UNAVAILABLE", "这条社区案例暂不可体验，请返回选择其他案例"));
    }

    private static Version version(ResultSet rs, int row) throws SQLException {
        var content = CommunityRedactor.sanitize(rs.getString("text"));
        if (!content.safe()) return null;
        boolean factOnly = rs.getBoolean("fact_only");
        var approved = new ArrayList<SimulationMode>(2);
        if (rs.getBoolean("compatible") && (factOnly || rs.getBoolean("watch_mode"))) approved.add(SimulationMode.WATCH);
        if (factOnly || rs.getBoolean("reverse_mode")) approved.add(SimulationMode.REVERSE);
        var enabled = new ArrayList<>(approved);
        if (!rs.getBoolean("branch_watch_enabled")) enabled.remove(SimulationMode.WATCH);
        if (!rs.getBoolean("branch_reverse_enabled")) enabled.remove(SimulationMode.REVERSE);
        var modes = new ArrayList<>(enabled);
        if (!rs.getBoolean("watch_enabled")) modes.remove(SimulationMode.WATCH);
        if (!rs.getBoolean("reverse_enabled")) modes.remove(SimulationMode.REVERSE);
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
        return new Version(rs.getString("branch_id"), new Scene(experience, clip(content.text(), 1600)),
                List.copyOf(approved), List.copyOf(enabled));
    }

    private static String publicText(String value, String fallback, int limit) {
        var safe = CommunityRedactor.sanitize(value);
        return safe.safe() && ReverseEducation.safeText(safe.text()) ? clip(safe.text(), limit) : fallback;
    }

    private static String clip(String text, int limit) {
        return text.codePointCount(0, text.length()) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }
}
