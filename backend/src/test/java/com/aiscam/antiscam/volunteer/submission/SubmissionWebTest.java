package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.domain.*;
import com.aiscam.antiscam.auth.service.AuthService;
import com.aiscam.antiscam.auth.web.AuthController;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.history.service.PersonalActivityService;
import com.aiscam.antiscam.history.web.HistoryVisitController;
import com.aiscam.antiscam.common.web.RequestIdFilter;
import com.aiscam.antiscam.config.JacksonConfig;
import com.aiscam.antiscam.config.SecurityConfig;
import com.aiscam.antiscam.volunteer.MembershipRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {SubmissionController.class, AppealController.class, VoiceTranscriptController.class,
        AuthController.class, HistoryVisitController.class}, excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@Import({SecurityConfig.class, JacksonConfig.class, RequestIdFilter.class, SubmissionAccess.class,
        SubmissionService.class})
class SubmissionWebTest {
    private static final String BASE = "/anti.scam/v1";
    private static final String CASES = BASE + "/cases";
    private static final String LIST = BASE + "/me/activity";
    private static final String KEY = "dbcad60c-f193-4a66-8d59-8c91aef4f619";
    private static final String CREATE = """
            {"category":"TASK_REBATE","text":"合成材料甲","sources":[],"requestKey":"%s"}
            """.formatted(KEY);
    private static final String REVISE = """
            {"baseVersionId":"23","text":"合成材料甲","sources":[],"answers":[],"requestKey":"%s"}
            """.formatted(KEY);
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean AuthService auth;
    @MockitoBean UserRepository users;
    @MockitoBean MembershipRepository memberships;
    @MockitoBean SubmissionRepository cases;
    @MockitoBean CaseReviewService reviews;
    @MockitoBean VoiceTranscriptService transcripts;
    @MockitoBean AppealService appeals;
    @MockitoBean PersonalActivityService personalActivity;
    private final MockHttpSession session = new MockHttpSession();
    private final User user = new User("sample", "fixture", UserRole.USER);

    private String csrf(String role) throws Exception {
        return csrf(session, role);
    }

    private String csrf(MockHttpSession target, String role) throws Exception {
        var response = mvc.perform(get(BASE + "/auth/csrf").session(target).header("X-Login-Role", role))
                .andExpect(status().isOk()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).at("/data/token").asText();
    }

    private void login(UserRole role) throws Exception {
        when(auth.authenticate("sample", "fixture")).thenReturn(new Account("7", "sample", role));
        mvc.perform(post(BASE + "/auth/login").session(session).header("X-CSRF-TOKEN", csrf("USER"))
                .contentType("application/json").content("{\"username\":\"sample\",\"password\":\"fixture\"}"))
                .andExpect(status().isOk());
        when(users.lockById(7)).thenReturn(Optional.of(user));
        when(users.findById(7L)).thenReturn(Optional.of(user));
    }

    private MembershipRepository.State active() {
        var state = mock(MembershipRepository.State.class);
        when(state.getStatus()).thenReturn("ACTIVE");
        when(memberships.current(7)).thenReturn(Optional.of(state));
        return state;
    }

    private void pending() {
        when(reviews.review(anyLong()))
                .thenReturn(new CaseReviewService.Review(ContentVerdict.PENDING, null, List.of(), List.of()));
    }

    private ResultActions submit(String path, String body) throws Exception {
        return mvc.perform(post(path).session(session).header("X-CSRF-TOKEN", csrf("USER"))
                .contentType("application/json").content(body));
    }

    @Test
    void requiresUserContextLiveAccountCsrfAndMembershipEvenForReplays() throws Exception {
        mvc.perform(get(CASES + "/12")).andExpect(status().isUnauthorized());
        login(UserRole.ADMIN);
        mvc.perform(get(LIST).session(session).param("kind", "SUBMISSION")).andExpect(status().isUnauthorized());
        login(UserRole.USER);
        mvc.perform(post(CASES).session(session).header("X-CSRF-TOKEN", csrf("ADMIN"))
                .contentType("application/json").content(CREATE)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        submit(CASES, CREATE).andExpect(status().isForbidden());
        var state = active();
        when(state.getStatus()).thenReturn("SUSPENDED");
        submit(CASES + "/12/versions", REVISE).andExpect(status().isForbidden());
        when(users.lockById(7)).thenReturn(Optional.of(new User("other", "fixture", UserRole.USER)));
        submit(CASES, CREATE).andExpect(status().isUnauthorized());
        when(users.findById(7L)).thenReturn(Optional.of(new User("sample", "fixture", UserRole.ADMIN)), Optional.empty());
        mvc.perform(get(CASES + "/12").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get(LIST).session(session).param("kind", "SUBMISSION")).andExpect(status().isUnauthorized());
        verifyNoInteractions(cases);
    }

    @Test
    void rejectsMalformedBodiesInjectedOwnershipUnsupportedInputsAndInvalidAmounts() throws Exception {
        login(UserRole.USER);
        active();
        submit(CASES, "{").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        for (String value : List.of("-1", "1.5", "4294967296", "\"0\"", "false")) {
            submit(CASES, CREATE.replace("}", ",\"reportedAmountYuan\":" + value + "}"))
                    .andExpect(status().isUnprocessableEntity());
        }
        String tooManyAnswers = REVISE.replace("\"answers\":[]",
                "\"answers\":[\"一\",\"二\",\"三\",\"四\",\"五\",\"六\"]");
        for (String body : List.of(CREATE.replace(KEY, "short"), CREATE.replace("合成材料甲", " "),
                CREATE.replace("TASK_REBATE", "x"), CREATE.replace("}", ",\"transcriptId\":\"1\"}"),
                CREATE.replace("[]", "[{\"type\":\"DOCUMENT\",\"quote\":\"甲\",\"ownerId\":\"8\"}]"),
                CREATE.replace("[]", "[{\"type\":\"OTHER\",\"quote\":\"甲\"}]"), tooManyAnswers)) {
            submit(CASES, body).andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        verifyNoInteractions(cases);
    }

    @Test
    void createsPrivateVersionAndReturnsExplicitUnknownThenReadsHistoryWithoutMembership() throws Exception {
        login(UserRole.USER);
        var state = active();
        pending();
        when(cases.append(any(), isNull(), any(), any())).thenAnswer(call -> {
            CaseTopic topic = call.getArgument(0);
            topic.id = 12L;
            var version = new CaseVersion(topic, null, call.getArgument(2), call.getArgument(3));
            version.id = 23L;
            topic.currentDraftId = version.id;
            when(cases.owned(7, 12)).thenReturn(topic);
            when(cases.version(7, 12L, 23)).thenReturn(version);
            return version;
        });
        var result = submit(CASES, CREATE).andExpect(status().isCreated()).andExpect(jsonPath("$.data.versionId").value("23"))
                .andExpect(jsonPath("$.data.completenessStatus").value("QUEUED"))
                .andExpect(jsonPath("$.requestId").isNotEmpty()).andReturn();
        assertTrue(mapper.readTree(result.getResponse().getContentAsByteArray()).at("/data/reportedAmountYuan").isNull());
        verify(cases).register(any(), eq("USER:7"), eq("POST /cases"), eq(KEY), any());
        when(state.getStatus()).thenReturn("SUSPENDED");
        submit(CASES, CREATE).andExpect(status().isForbidden());
        mvc.perform(get(CASES + "/12").session(session).param("versionId", "23"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.visibility").value("PRIVATE"))
                .andExpect(jsonPath("$.data.reviewVerdict").value("PENDING")).andExpect(jsonPath("$.data.stars").doesNotExist())
                .andExpect(jsonPath("$.data.text").value("合成材料甲"));
    }

    @Test
    void ownershipPrecedesReceiptAndReplayPrecedesStaleBase() throws Exception {
        login(UserRole.USER);
        active();
        pending();
        when(cases.owned(7, 99)).thenThrow(ApiException.notFound());
        submit(CASES + "/99/versions", REVISE).andExpect(status().isNotFound());
        mvc.perform(get(CASES + "/99").session(session)).andExpect(status().isNotFound());
        verify(cases, never()).receipt(any(), any(), any());
        var topic = new CaseTopic(7, "TASK_REBATE", Instant.EPOCH);
        topic.id = 12L;
        topic.currentDraftId = 31L;
        when(cases.owned(7, 12)).thenReturn(topic);
        String path = CASES + "/12/versions";
        submit(path, REVISE).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        var input = CaseInput.parse(mapper.readTree(REVISE), true);
        var result = new CaseVersion(topic, null, input, Instant.EPOCH);
        result.id = 25L;
        when(cases.receipt("USER:7", "POST /cases/12/versions", KEY))
                .thenReturn(Optional.of(new SubmissionRepository.Receipt(input.fingerprint(mapper), 25)));
        when(cases.version(7, 12L, 25)).thenReturn(result);
        submit(path, REVISE).andExpect(status().isCreated()).andExpect(jsonPath("$.data.versionId").value("25"));
        for (String changed : List.of(REVISE.replace("甲", "乙"), REVISE.replace("23", "24"),
                REVISE.replace("}", ",\"reportedAmountYuan\":null}"))) {
            submit(path, changed).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        }
        verify(cases, never()).append(any(), any(), any(), any());
    }

    @Test
    void listRestrictsKindAndBindsCursorWithoutExposingText() throws Exception {
        login(UserRole.USER);
        for (String suffix : List.of("", "?kind=UNKNOWN", "?kind=SUBMISSION&limit=101", "?kind=SUBMISSION&limit=x")) {
            mvc.perform(get(LIST + suffix).session(session)).andExpect(status().isBadRequest());
        }
        when(personalActivity.list(7, PersonalActivityService.Kind.VIDEO, null, 20))
                .thenReturn(new PersonalActivityService.Page<>(List.of(), null));
        mvc.perform(get(LIST + "?kind=VIDEO").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get(LIST + "?kind=SUBMISSION&cursor=invalid").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        var topic = new CaseTopic(7, "TASK_REBATE", Instant.EPOCH);
        topic.id = 12L;
        when(cases.list(7, null, 0, 2)).thenReturn(List.of(topic, topic));
        mvc.perform(get(LIST + "?kind=SUBMISSION&limit=1").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].targetId").value("12"))
                .andExpect(jsonPath("$.data.items[0].contractVersion").value(4))
                .andExpect(jsonPath("$.data.items[0].text").doesNotExist()).andExpect(jsonPath("$.data.nextCursor").isNotEmpty());
    }

    @Test
    void personalActivityAndVisitUseTheCurrentUserAndRequireCsrfForVisits() throws Exception {
        var kind = PersonalActivityService.Kind.FOOTPRINT;
        var list = LIST + "?kind=FOOTPRINT";
        var visit = BASE + "/history/12/visits";
        mvc.perform(get(list)).andExpect(status().isUnauthorized());
        login(UserRole.USER);
        when(personalActivity.list(7, kind, null, 20))
                .thenReturn(new PersonalActivityService.Page(List.of(), null));
        mvc.perform(get(list).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty()).andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        mvc.perform(get(list + "&owner=8").session(session)).andExpect(status().isBadRequest());
        mvc.perform(post(visit).session(session)).andExpect(status().isForbidden());
        when(personalActivity.openWatch(7, "12")).thenThrow(ApiException.notFound());
        mvc.perform(post(visit).session(session).header("X-CSRF-TOKEN", csrf("USER"))).andExpect(status().isNotFound());
        verify(personalActivity).openWatch(7, "12");
    }

    @Test
    void appealAndVoiceEndpointsRequireUserAndCsrf() throws Exception {
        String appeal = CASES + "/12/appeals";
        String appealBody = "{\"versionId\":\"23\",\"reason\":\"合成理由\",\"requestKey\":\"" + KEY + "\"}";
        var anonymous = new MockHttpSession();
        String anonymousToken = csrf(anonymous, "USER");
        mvc.perform(post(appeal).session(anonymous).header("X-CSRF-TOKEN", anonymousToken)
                .contentType("application/json").content(appealBody)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/voice-transcripts/1")).andExpect(status().isUnauthorized());
        login(UserRole.ADMIN);
        mvc.perform(post(appeal).session(session).header("X-CSRF-TOKEN", csrf("USER"))
                .contentType("application/json").content(appealBody)).andExpect(status().isUnauthorized());
        login(UserRole.USER);
        active();
        when(appeals.submit(any(), eq("12"), any())).thenReturn(new AppealService.Issue("77", "APPEAL", "23",
                "合成理由", "OPEN", 0, null, null, List.of(), false));
        submit(appeal, appealBody).andExpect(status().isCreated()).andExpect(jsonPath("$.data.issueId").value("77"));
        var audio = new MockMultipartFile("audio", "sample.wav", "audio/wav", new byte[] {1, 2, 3});
        when(transcripts.upload(any(), any())).thenReturn(new VoiceTranscriptService.TranscriptView("9", "PENDING",
                Instant.EPOCH, null, null));
        mvc.perform(multipart(BASE + "/voice-transcripts").file(audio).param("purpose", "SUBMISSION")
                        .param("requestKey", KEY).session(session).header("X-CSRF-TOKEN", csrf("USER")))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.transcriptId").value("9"));
        when(transcripts.get(any(), eq("9"))).thenReturn(new VoiceTranscriptService.TranscriptView("9", "READY",
                Instant.EPOCH, "合成转写", null));
        mvc.perform(get(BASE + "/voice-transcripts/9").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("READY"));
    }
}
