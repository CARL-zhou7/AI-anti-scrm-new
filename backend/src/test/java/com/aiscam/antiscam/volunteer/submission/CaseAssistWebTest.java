package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.agent.LlmClient;
import com.aiscam.antiscam.auth.domain.User;
import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.service.AuthService;
import com.aiscam.antiscam.auth.web.AuthController;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.web.RequestIdFilter;
import com.aiscam.antiscam.config.JacksonConfig;
import com.aiscam.antiscam.config.SecurityConfig;
import com.aiscam.antiscam.volunteer.MembershipRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {CaseAssistController.class, AuthController.class},
        excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@Import({SecurityConfig.class, JacksonConfig.class, RequestIdFilter.class, SubmissionAccess.class,
        CaseAssistService.class})
class CaseAssistWebTest {
    private static final String BASE = "/anti.scam/v1";
    private static final String ASSIST = BASE + "/cases/assist";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean AuthService auth;
    @MockitoBean UserRepository users;
    @MockitoBean MembershipRepository memberships;
    @MockitoBean LlmClient llm;

    private final MockHttpSession session = new MockHttpSession();
    private final User user = new User("sample", "fixture", UserRole.USER);

    private String csrf() throws Exception {
        var response = mvc.perform(get(BASE + "/auth/csrf").session(session).header("X-Login-Role", "USER"))
                .andExpect(status().isOk()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).at("/data/token").asText();
    }

    private void login(MembershipRepository.State state) throws Exception {
        when(auth.authenticate("sample", "fixture")).thenReturn(new Account("7", "sample", UserRole.USER));
        mvc.perform(post(BASE + "/auth/login").session(session).header("X-CSRF-TOKEN", csrf())
                .contentType("application/json").content("{\"username\":\"sample\",\"password\":\"fixture\"}"))
                .andExpect(status().isOk());
        when(users.findById(7L)).thenReturn(Optional.of(user));
        when(memberships.current(7)).thenReturn(Optional.of(state));
    }

    private MembershipRepository.State membership(String status) {
        var state = mock(MembershipRepository.State.class);
        when(state.getStatus()).thenReturn(status);
        return state;
    }

    private String draftJson() {
        return """
                {"category":"FAKE_INVESTMENT","text":"某女士被拉入所谓投资群，群内以内部渠道为名诱导转账，先小额返利再要求大额充值，最终无法提现。",
                 "sources":[{"type":"DOCUMENT","locator":"投稿人粘贴的新闻材料","quote":"群内宣称有内部渠道，稳赚不赔。"}],
                 "reportedAmountYuan":120000,"summary":"已提取，请核对"}
                """;
    }

    @Test
    void requiresLoginAndCsrfAndReturnsTheDraftForAnActiveVolunteer() throws Exception {
        var body = "{\"news\":\"一条足够长的合成新闻材料，用于整理案例。\"}";
        mvc.perform(post(ASSIST).session(session).header("X-CSRF-TOKEN", csrf())
                        .contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());

        login(membership("ACTIVE"));
        mvc.perform(post(ASSIST).session(session).contentType("application/json").content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        when(llm.completeJson(any())).thenReturn(draftJson());
        mvc.perform(post(ASSIST).session(session).header("X-CSRF-TOKEN", csrf())
                        .contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.category").value("FAKE_INVESTMENT"))
                .andExpect(jsonPath("$.data.reportedAmountYuan").value(120000))
                .andExpect(jsonPath("$.data.sources[0].type").value("DOCUMENT"));
    }

    @Test
    void blocksSuspendedVolunteersBeforeCallingTheModel() throws Exception {
        login(membership("SUSPENDED"));
        mvc.perform(post(ASSIST).session(session).header("X-CSRF-TOKEN", csrf())
                        .contentType("application/json")
                        .content("{\"news\":\"一条足够长的合成新闻材料，用于整理案例。\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(llm);
    }

    @Test
    void mapsAModelFailureToBadGatewayWithoutWritingAnything() throws Exception {
        login(membership("ACTIVE"));
        when(llm.completeJson(any())).thenReturn("not json");
        mvc.perform(post(ASSIST).session(session).header("X-CSRF-TOKEN", csrf())
                        .contentType("application/json")
                        .content("{\"news\":\"一条足够长的合成新闻材料，用于整理案例。\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("AI_ASSIST_FAILED"));
    }
}
