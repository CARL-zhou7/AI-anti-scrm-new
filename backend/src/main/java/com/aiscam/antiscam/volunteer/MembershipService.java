package com.aiscam.antiscam.volunteer;

import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MembershipService {
    public record Membership(String userId, String status, String version) {}
    public record Change(String status, String reason, String expectedVersion) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ListedUser(String userId, String displayName, String volunteerStatus, String version) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UserPage(List<ListedUser> items, String nextCursor) {}

    private final UserRepository users;
    private final MembershipRepository memberships;
    private final SignedCursor cursors = new SignedCursor();

    public MembershipService(UserRepository users, MembershipRepository memberships) {
        this.users = users;
        this.memberships = memberships;
    }

    @Transactional(readOnly = true)
    public Membership current(long userId) {
        String id = Long.toString(userId);
        return memberships.current(userId)
                .map(row -> new Membership(id, row.getStatus(), Long.toString(row.getVersion())))
                .orElseGet(() -> new Membership(id, "NONE", "0"));
    }

    @Transactional(readOnly = true)
    public UserPage list(String adminId, String query, String cursor, int limit) {
        if (limit < 1 || limit > 100 || query != null && (query.isBlank() || query.codePointCount(0, query.length()) > 256)) {
            throw new ApiException(400, "INVALID_REQUEST", "请检查搜索条件和分页大小");
        }
        String filter = query == null ? "" : query;
        String scope = "ADMIN_USERS|createdAtDesc,idDesc|" + filter;
        Instant before = null;
        long id = 0;
        if (cursor != null) {
            String[] key = cursors.decode(scope, adminId, cursor).orElseThrow(ApiException::invalidCursor).split(":");
            before = Instant.ofEpochMilli(Long.parseLong(key[0]));
            id = Long.parseLong(key[1]);
        }
        var rows = memberships.listUsers(filter, before, id, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            next = cursors.encode(scope, adminId, last.getCreatedMillis() + ":" + last.getUserId());
        }
        return new UserPage(rows.stream().limit(limit).map(row -> new ListedUser(Long.toString(row.getUserId()),
                row.getDisplayName(), row.getVolunteerStatus(), Long.toString(row.getVersion()))).toList(), next);
    }

    @Transactional
    public Membership change(long adminId, long userId, Change input, String requestId) {
        String reason = input.reason();
        if (!("ACTIVE".equals(input.status()) || "SUSPENDED".equals(input.status()))
                || reason == null || reason.isBlank() || reason.codePointCount(0, reason.length()) > 16000
                || input.expectedVersion() == null || !input.expectedVersion().matches("0|[1-9][0-9]{0,19}")) {
            throw new ApiException(422, "VALIDATION_FAILED", "请检查资格状态、变更原因和版本");
        }
        // The account exists even before the first grant, so concurrent creators lock the same row.
        users.lockById(userId).filter(user -> user.getRole() == UserRole.USER && !user.isDeleted())
                .orElseThrow(ApiException::notFound);
        Membership before = current(userId);
        if (!before.version().equals(input.expectedVersion())) throw conflict();
        long version = Long.parseLong(before.version());
        Instant now = Instant.now();
        if (version == 0) {
            memberships.create(userId, input.status(), adminId, now);
        } else if (memberships.change(userId, input.status(), adminId, now, version) != 1) {
            throw conflict();
        }
        Membership after = new Membership(before.userId(), input.status(), Long.toString(version + 1));
        memberships.audit(adminId, "volunteer_membership:" + userId, before.status() + ":" + before.version(),
                after.status() + ":" + after.version(), reason, requestId, now);
        return after;
    }

    private static ApiException conflict() {
        return new ApiException(409, "VERSION_CONFLICT", "志愿者资格已变更，请刷新后确认");
    }
}
