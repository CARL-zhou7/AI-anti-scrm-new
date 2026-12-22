package com.aiscam.antiscam.volunteer;

import com.aiscam.antiscam.auth.domain.*;
import com.aiscam.antiscam.auth.service.AuthService;
import com.aiscam.antiscam.auth.web.AuthController;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.web.RequestIdFilter;
import com.aiscam.antiscam.config.JacksonConfig;
import com.aiscam.antiscam.config.SecurityConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {MembershipController.class, AuthController.class},
        excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@Import({SecurityConfig.class, JacksonConfig.class, RequestIdFilter.class, MembershipService.class})
class MembershipWebTest {
    private static final String BASE = "/anti.scam/v1";
    private static final String MINE = BASE + "/me/membership";
    private static final String LIST = BASE + "/admin/users";
    private static final String GRANT = "{\"status\":\"ACTIVE\",\"reason\":\"verified\",\"expectedVersion\":\"0\"}";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean AuthService auth;
    @MockitoBean UserRepository users;
    @MockitoBean MembershipRepository memberships;
    private final MockHttpSession session = new MockHttpSession();

    private String token(String role) throws Exception {
        var result = mvc.perform(get(BASE + "/auth/csrf").session(session).header("X-Login-Role", role))
                .andExpect(status().isOk()).andReturn();
        return mapper.readTree(result.getResponse().getContentAsByteArray()).at("/data/token").asText();
    }

    private void login(UserRole role) throws Exception {
        String name = role.name();
        when(auth.authenticate(name, "fixture")).thenReturn(new Account(role == UserRole.USER ? "7" : "9", name, role));
        mvc.perform(post(BASE + "/auth/login").session(session).header("X-CSRF-TOKEN", token("USER"))
                .contentType("application/json").content("{\"username\":\"" + name + "\",\"password\":\"fixture\"}"))
                .andExpect(status().isOk());
    }

    private ResultActions update(String csrf, String body) throws Exception {
        return mvc.perform(put(LIST + "/7/volunteer").session(session).header("X-CSRF-TOKEN", csrf)
                .contentType("application/json").content(body));
    }

    @Test
    void sameUserSessionReadsLiveStateWithoutCreatingMembership() throws Exception {
        mvc.perform(get(MINE)).andExpect(status().isUnauthorized());
        login(UserRole.ADMIN);
        mvc.perform(get(MINE).session(session)).andExpect(status().isUnauthorized());
        login(UserRole.USER);
        mvc.perform(get(MINE).session(session).param("userId", "8")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value("7")).andExpect(jsonPath("$.data.status").value("NONE"))
                .andExpect(jsonPath("$.data.version").value("0"));
        var state = mock(MembershipRepository.State.class);
        when(memberships.current(7)).thenReturn(Optional.of(state));
        when(state.getStatus()).thenReturn("ACTIVE", "SUSPENDED");
        when(state.getVersion()).thenReturn(1L, 2L);
        mvc.perform(get(MINE).session(session)).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        mvc.perform(get(MINE).session(session)).andExpect(jsonPath("$.data.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.data.version").value("2"));
        verify(memberships, times(3)).current(7);
        verifyNoMoreInteractions(memberships);
    }

    @Test
    void adminScopeAndTokenRequiredAndAuditUsesAuthenticatedActorAndRequestId() throws Exception {
        login(UserRole.USER);
        mvc.perform(get(LIST).session(session)).andExpect(status().isUnauthorized());
        update(token("ADMIN"), GRANT).andExpect(status().isUnauthorized());
        login(UserRole.ADMIN);
        update(token("USER"), GRANT).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(put(LIST + "/7/volunteer").session(session)).andExpect(status().isForbidden());
        verifyNoInteractions(memberships);
        verify(users, never()).lockById(anyLong());
        when(users.lockById(7)).thenReturn(Optional.of(new User("test", "fixture", UserRole.USER)));
        var result = update(token("ADMIN"), GRANT).andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value("1"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE")).andExpect(jsonPath("$.data.userId").value("7"))
                .andExpect(jsonPath("$.requestId").isNotEmpty()).andReturn();
        verify(memberships).create(eq(7L), eq("ACTIVE"), eq(9L), any());
        verify(memberships).audit(eq(9L), eq("volunteer_membership:7"), eq("NONE:0"), eq("ACTIVE:1"),
                eq("verified"), eq(result.getResponse().getHeader("X-Request-ID")), any());
    }

    @Test
    void rejectsInvalidFieldsMalformedRequestsAndUnknownAccounts() throws Exception {
        login(UserRole.ADMIN);
        String token = token("ADMIN");
        update(token, "{").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        for (String body : List.of("{}", GRANT.replace("ACTIVE", "NONE"), GRANT.replace("verified", " "),
                GRANT.replace("\"0\"", "0"), GRANT.replace("\"0\"", "\"01\""), GRANT.replace("}", ",\"role\":\"USER\"}"))) {
            update(token, body).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        verifyNoInteractions(users);
        update(token, GRANT).andExpect(status().isNotFound());
        when(users.lockById(7)).thenReturn(Optional.of(new User("admin", "fixture", UserRole.ADMIN)));
        update(token, GRANT).andExpect(status().isNotFound());
        verifyNoInteractions(memberships);
    }

    @Test
    void listOnlyProjectsPublicAccountFieldsAndMembershipVersion() throws Exception {
        login(UserRole.ADMIN);
        var row = mock(MembershipRepository.UserRow.class);
        when(row.getUserId()).thenReturn(7L);
        when(row.getDisplayName()).thenReturn("sample");
        when(memberships.listUsers("sample", null, 0, 21)).thenReturn(List.of(row));
        mvc.perform(get(LIST).session(session).param("query", "sample")).andExpect(status().isOk())
                .andExpect(content().json("""
                    {"data":{"items":[{"userId":"7","displayName":"sample","version":"0"}]}}
                    """)).andExpect(jsonPath("$.data.items[0].volunteerStatus").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].passwordHash").doesNotExist())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        for (String limit : List.of("0", "101", "bad")) {
            mvc.perform(get(LIST).session(session).param("limit", limit)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }
}
