package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.agent.AgentCallException;
import com.aiscam.antiscam.agent.LlmClient;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CaseAssistServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final SubmissionAccess access = mock(SubmissionAccess.class);
    private final Account account = new Account("7", "sample", UserRole.USER);

    @Test
    void parsesAModelDraftAndKeepsUnknownAmountDistinct() throws Exception {
        AtomicReference<LlmClient.LlmRequest> captured = new AtomicReference<>();
        LlmClient llm = request -> {
            captured.set(request);
            return """
                    ```json
                    {"category":"虚假投资理财诈骗","text":"某女士被拉入所谓投资群，群内以内部渠道为名诱导转账，先小额返利再要求大额充值，最终无法提现。",
                     "sources":[{"type":"DOCUMENT","locator":"投稿人粘贴的新闻材料","quote":"群内宣称有内部渠道，稳赚不赔。"}],
                     "reportedAmountYuan":120000,"summary":"已提取虚假投资案例，请核对金额与话术。"}
                    ```
                    """;
        };
        when(access.account(account, false, true)).thenReturn(7L);
        var service = new CaseAssistService(access, llm, mapper);

        var draft = service.analyze(account, mapper.readTree("{\"news\":\"一条足够长的合成新闻材料，用于整理案例。\"}"));

        assertEquals("虚假投资理财诈骗", draft.category());
        assertTrue(draft.text().contains("内部渠道"));
        assertEquals(1, draft.sources().size());
        assertEquals("DOCUMENT", draft.sources().getFirst().type());
        assertEquals(120000L, draft.reportedAmountYuan());
        assertEquals("已提取虚假投资案例，请核对金额与话术。", draft.summary());
        assertEquals("case-assist", captured.get().scriptKey());
        assertTrue(captured.get().prompt().contains("合成新闻材料"));
    }

    @Test
    void nullAmountStaysUnknownAndZeroStaysExplicitZero() throws Exception {
        when(access.account(account, false, true)).thenReturn(7L);
        var service = new CaseAssistService(access, request -> """
                {"category":"TASK_REBATE","text":"一段至少二十个字的合成案例正文，描述刷单返利的话术和转账过程。",
                 "sources":[],"reportedAmountYuan":null,"summary":"请核对"}
                """, mapper);

        var draft = service.analyze(account, mapper.readTree("{\"news\":\"另一条足够长的合成新闻材料。\"}"));

        assertEquals("TASK_REBATE", draft.category());
        assertNull(draft.reportedAmountYuan());
    }

    @Test
    void rejectsShortInputBeforeCallingTheModel() throws Exception {
        var service = new CaseAssistService(access, request -> {
            throw new AssertionError("model must not be called");
        }, mapper);

        var failure = assertThrows(ApiException.class,
                () -> service.analyze(account, mapper.readTree("{\"news\":\"太短\"}")));

        assertEquals(422, failure.status);
        assertEquals("VALIDATION_FAILED", failure.code);
    }

    @Test
    void mapsUnparseableOrInvalidModelOutputToBadGateway() throws Exception {
        when(access.account(account, false, true)).thenReturn(7L);
        var service = new CaseAssistService(access, request -> "not json", mapper);

        var failure = assertThrows(ApiException.class,
                () -> service.analyze(account, mapper.readTree("{\"news\":\"一条足够长的合成新闻材料。\"}")));

        assertEquals(502, failure.status);
        assertEquals("AI_ASSIST_FAILED", failure.code);
        assertTrue(failure.getMessage().contains("左侧内容未被修改"));
    }

    @Test
    void rejectsAnInvalidCategoryOrTextualAmountFromTheModel() throws Exception {
        when(access.account(account, false, true)).thenReturn(7L);
        var blankCategory = new CaseAssistService(access, request -> """
                {"category":"","text":"一段至少二十个字的合成案例正文，描述刷单返利的话术和转账过程。",
                 "sources":[]}
                """, mapper);
        assertEquals(502, assertThrows(ApiException.class,
                () -> blankCategory.analyze(account, mapper.readTree("{\"news\":\"一条足够长的合成新闻材料。\"}")))
                .status);

        var textualAmount = new CaseAssistService(access, request -> """
                {"category":"TASK_REBATE","text":"一段至少二十个字的合成案例正文，描述刷单返利的话术和转账过程。",
                 "sources":[],"reportedAmountYuan":"很多"}
                """, mapper);
        assertEquals(502, assertThrows(ApiException.class,
                () -> textualAmount.analyze(account, mapper.readTree("{\"news\":\"一条足够长的合成新闻材料。\"}")))
                .status);
    }

    @Test
    void propagatesTheVolunteerGateAndModelFailures() throws Exception {
        when(access.account(account, false, true))
                .thenThrow(new ApiException(403, "FORBIDDEN", "需要有效的志愿者资格"));
        var blocked = new CaseAssistService(access, request -> "{}", mapper);
        assertEquals(403, assertThrows(ApiException.class,
                () -> blocked.analyze(account, mapper.readTree("{\"news\":\"一条足够长的合成新闻材料。\"}")))
                .status);

        doReturn(7L).when(access).account(account, false, true);
        var unavailable = new CaseAssistService(access, request -> {
            throw new AgentCallException(AgentCallException.Category.REPORT, true, "quota");
        }, mapper);
        assertEquals(502, assertThrows(ApiException.class,
                () -> unavailable.analyze(account, mapper.readTree("{\"news\":\"一条足够长的合成新闻材料。\"}")))
                .status);
    }
}
