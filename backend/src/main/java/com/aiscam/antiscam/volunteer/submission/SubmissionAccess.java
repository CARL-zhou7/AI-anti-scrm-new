package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.MembershipRepository;
import org.springframework.stereotype.Component;

/** Single place that re-checks the live account, role and (when required) volunteer membership. */
@Component
public class SubmissionAccess {
    private final UserRepository users;
    private final MembershipRepository memberships;

    public SubmissionAccess(UserRepository users, MembershipRepository memberships) {
        this.users = users;
        this.memberships = memberships;
    }

    public long account(Account account, boolean write, boolean volunteer) {
        long id = Long.parseLong(account.id());
        // The same row serializes grants, suspension, retries and competing revisions.
        (write ? users.lockById(id) : users.findById(id))
                .filter(user -> user.getRole() == UserRole.USER && account.role() == UserRole.USER
                        && !user.isDeleted() && user.getAuthVersion() == account.authVersion()
                        && user.getUsername().equals(account.username()))
                .orElseThrow(() -> new ApiException(401, "UNAUTHENTICATED", "账户信息已变更，请重新登录"));
        if (volunteer && memberships.current(id)
                .filter(m -> "ACTIVE".equals(m.getStatus())).isEmpty()) {
            throw new ApiException(403, "FORBIDDEN", "需要有效的志愿者资格");
        }
        return id;
    }
}
