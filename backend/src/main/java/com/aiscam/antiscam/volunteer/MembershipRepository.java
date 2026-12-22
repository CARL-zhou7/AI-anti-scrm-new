package com.aiscam.antiscam.volunteer;

import com.aiscam.antiscam.auth.domain.User;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface MembershipRepository extends Repository<User, Long> {
    interface State {
        String getStatus();
        long getVersion();
    }

    interface UserRow {
        long getUserId();
        String getDisplayName();
        long getCreatedMillis();
        String getVolunteerStatus();
        long getVersion();
    }

    @Query(value = "SELECT status, row_version AS version FROM volunteer_membership WHERE user_id = :userId",
            nativeQuery = true)
    Optional<State> current(long userId);

    @Query(value = """
            SELECT u.id AS userId, u.username AS displayName,
                   TIMESTAMPDIFF(MICROSECOND, '1970-01-01', u.created_at) DIV 1000 AS createdMillis,
                   m.status AS volunteerStatus, COALESCE(m.row_version, 0) AS version
            FROM sys_user u LEFT JOIN volunteer_membership m ON m.user_id = u.id
            WHERE u.role = 'USER' AND u.deleted_at IS NULL AND LOCATE(LOWER(:query), u.username_key) > 0
              AND (:before IS NULL OR u.created_at < :before OR (u.created_at = :before AND u.id < :id))
            ORDER BY u.created_at DESC, u.id DESC LIMIT :size
            """, nativeQuery = true)
    List<UserRow> listUsers(String query, Instant before, long id, int size);

    @Modifying
    @Query(value = """
            INSERT INTO volunteer_membership (user_id, status, row_version, changed_by, changed_at, created_at, updated_at)
            VALUES (:userId, :status, 1, :adminId, :now, :now, :now)
            """, nativeQuery = true)
    void create(long userId, String status, long adminId, Instant now);

    @Modifying
    @Query(value = """
            UPDATE volunteer_membership SET status = :status, row_version = row_version + 1,
                changed_by = :adminId, changed_at = :now, updated_at = :now
            WHERE user_id = :userId AND row_version = :expected
            """, nativeQuery = true)
    int change(long userId, String status, long adminId, Instant now, long expected);

    @Modifying
    @Query(value = """
            INSERT INTO audit_event (actor_id, actor_kind, action, object_ref, before_ref, after_ref, reason, request_id, created_at)
            VALUES (:adminId, 'ADMIN', 'VOLUNTEER_CHANGE', :objectRef, :beforeRef, :afterRef, :reason, :requestId, :now)
            """, nativeQuery = true)
    void audit(long adminId, String objectRef, String beforeRef, String afterRef, String reason, String requestId, Instant now);
}
