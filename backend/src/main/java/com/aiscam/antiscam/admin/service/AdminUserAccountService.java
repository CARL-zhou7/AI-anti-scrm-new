package com.aiscam.antiscam.admin.service;

import com.aiscam.antiscam.auth.domain.User;
import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.username.PasswordPolicy;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.RequestIds;
import com.aiscam.antiscam.volunteer.MembershipRepository;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminUserAccountService {
    private final UserRepository users;
    private final MembershipRepository memberships;
    private final PasswordEncoder encoder;
    private final JdbcTemplate jdbc;

    public AdminUserAccountService(UserRepository users, MembershipRepository memberships, PasswordEncoder encoder, JdbcTemplate jdbc) {
        this.users = users;
        this.memberships = memberships;
        this.encoder = encoder;
        this.jdbc = jdbc;
    }

    @Transactional
    public Account resetPassword(long adminId, long userId, String password, String confirmation) {
        PasswordPolicy.validate(password, confirmation);
        User user = lockUser(userId);
        if (user.isDeleted()) throw ApiException.notFound();
        Account before = Account.from(user);
        user.resetPassword(encoder.encode(password));
        audit(adminId, userId, "USER_PASSWORD_RESET", "ACTIVE", "管理员重置密码", Instant.now());
        return before;
    }

    @Transactional
    public Account removeAccess(long adminId, long userId) {
        User user = lockUser(userId);
        if (user.isDeleted()) return null;
        Account before = Account.from(user);
        Instant now = Instant.now();
        memberships.current(userId).filter(current -> "ACTIVE".equals(current.getStatus())).ifPresent(current -> {
            if (memberships.change(userId, "SUSPENDED", adminId, now, current.getVersion()) != 1) {
                throw new ApiException(409, "VERSION_CONFLICT", "资格已变更，请刷新后重新操作");
            }
        });
        user.removeAccess(now);
        audit(adminId, userId, "USER_REMOVED", "REMOVED", "管理员删除账号访问权限", now);
        return before;
    }

    private User lockUser(long userId) {
        return users.lockById(userId).filter(user -> user.getRole() == UserRole.USER).orElseThrow(ApiException::notFound);
    }

    private void audit(long adminId, long userId, String action, String after, String reason, Instant at) {
        jdbc.update("""
                INSERT INTO audit_event (actor_id, actor_kind, action, object_ref, before_ref, after_ref, reason, request_id, created_at)
                VALUES (?, 'ADMIN', ?, ?, 'ACTIVE', ?, ?, ?, ?)
                """, adminId, action, "sys_user:" + userId, after, reason, RequestIds.current(), Timestamp.from(at));
    }
}
