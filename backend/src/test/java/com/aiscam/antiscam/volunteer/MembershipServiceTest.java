package com.aiscam.antiscam.volunteer;

import com.aiscam.antiscam.auth.domain.*;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.MembershipService.Change;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MembershipServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final MembershipRepository memberships = mock(MembershipRepository.class);
    private final MembershipService service = new MembershipService(users, memberships);

    @Test
    void staleVersionAndLostUpdateNeverAudit() {
        when(users.lockById(7)).thenReturn(Optional.of(new User("sample", "fixture", UserRole.USER)));
        var change = new Change("SUSPENDED", "review", "1");
        assertEquals(409, assertThrows(ApiException.class, () -> service.change(9, 7, change, "req")).status);
        var row = mock(MembershipRepository.State.class);
        when(row.getStatus()).thenReturn("ACTIVE");
        when(row.getVersion()).thenReturn(1L);
        when(memberships.current(7)).thenReturn(Optional.of(row));
        assertEquals("VERSION_CONFLICT", assertThrows(ApiException.class,
                () -> service.change(9, 7, new Change("ACTIVE", "retry", "0"), "req")).code);
        assertEquals(409, assertThrows(ApiException.class, () -> service.change(9, 7, change, "req")).status);
        verify(memberships, never()).audit(anyLong(), any(), any(), any(), any(), any(), any());
        when(memberships.change(eq(7L), eq("SUSPENDED"), eq(9L), any(), eq(1L))).thenReturn(1);
        assertEquals("2", service.change(9, 7, change, "req").version());
        verify(memberships).audit(eq(9L), eq("volunteer_membership:7"), eq("ACTIVE:1"), eq("SUSPENDED:2"),
                eq("review"), eq("req"), any());
    }

    @Test
    void cursorBindsAdminSearchAndLastVisibleRow() {
        var row = mock(MembershipRepository.UserRow.class);
        when(row.getUserId()).thenReturn(7L);
        when(row.getCreatedMillis()).thenReturn(1234L);
        when(row.getVolunteerStatus()).thenReturn("ACTIVE");
        when(row.getVersion()).thenReturn(3L);
        when(memberships.listUsers("sample", null, 0, 2)).thenReturn(List.of(row, row));
        var page = service.list("9", "sample", null, 1);
        assertEquals(1, page.items().size());
        assertEquals("3", page.items().getFirst().version());
        String cursor = page.nextCursor();
        assertNotNull(cursor);
        assertEquals("INVALID_CURSOR", assertThrows(ApiException.class, () -> service.list("8", "sample", cursor, 1)).code);
        assertEquals("INVALID_CURSOR", assertThrows(ApiException.class, () -> service.list("9", "other", cursor, 1)).code);
        assertNull(service.list("9", "sample", cursor, 1).nextCursor());
        verify(memberships).listUsers("sample", Instant.ofEpochMilli(1234), 7, 2);
    }
}
