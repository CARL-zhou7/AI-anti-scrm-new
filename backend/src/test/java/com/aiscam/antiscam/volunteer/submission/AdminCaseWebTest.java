package com.aiscam.antiscam.volunteer.submission;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.service.AuthService;
import com.aiscam.antiscam.auth.web.AuthController;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.web.RequestIdFilter;
import com.aiscam.antiscam.config.JacksonConfig;
import com.aiscam.antiscam.config.SecurityConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {AdminCaseController.class, AuthController.class},
        excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@Import({SecurityConfig.class, JacksonConfig.class, RequestIdFilter.class})
class AdminCaseWebTest {
    private static final String BASE = "/anti.scam/v1";
    private static final String PATH = BASE + "/admin/cases/5";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean AuthService auth;
    @MockitoBean AdminCaseService service;

    private String csrf(MockHttpSession session, String role) throws Exception {
        var response = mvc.perform(get(BASE + "/auth/csrf").session(session).header("X-Login-Role", role))
                .andExpect(status().isOk()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).at("/data/token").asText();
    }

    private void login(MockHttpSession session, UserRole role) throws Exception {
        when(auth.authenticate("sample", "fixture"))
                .thenReturn(new Account("2", "sample", role));
        mvc.perform(post(BASE + "/auth/login").session(session)
                        .header("X-CSRF-TOKEN", csrf(session, "USER"))
                        .contentType("application/json")
                        .content("{\"username\":\"sample\",\"password\":\"fixture\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void anonymousCannotReadTheGovernanceView() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void anAdminGetsTheRedactedDetailAndAUserIsForbidden() throws Exception {
        var adminSession = new MockHttpSession();
        login(adminSession, UserRole.ADMIN);
        var view = new AdminCaseService.AdminCase("5", "9", "冒充公检法诈骗", "合成正文 [已脱敏]",
                "PASS", 4, List.of(), List.of(), "RETURNED", List.of());
        when(service.detail(any(), eq("5"), isNull())).thenReturn(view);
        mvc.perform(get(PATH).session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.topicId").value("5"))
                .andExpect(jsonPath("$.data.visibility").value("RETURNED"))
                .andExpect(jsonPath("$.data.stars").value(4));

        var userSession = new MockHttpSession();
        login(userSession, UserRole.USER);
        mvc.perform(get(PATH).session(userSession)).andExpect(status().isUnauthorized());
        verify(service, times(1)).detail(any(), eq("5"), isNull());
    }
}
