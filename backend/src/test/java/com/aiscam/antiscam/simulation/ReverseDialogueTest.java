package com.aiscam.antiscam.simulation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiscam.antiscam.agent.AgentCallException;
import com.aiscam.antiscam.agent.AgentModels.AgentScene;
import com.aiscam.antiscam.agent.AgentModels.DialogueLine;
import com.aiscam.antiscam.agent.AgentRunner;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.config.SimulationProperties;
import com.aiscam.antiscam.content.domain.ScenarioCode;
import com.aiscam.antiscam.content.web.dto.VictimView;
import com.aiscam.antiscam.simulation.domain.*;
import com.aiscam.antiscam.simulation.engine.SimulationSignals;
import com.aiscam.antiscam.simulation.service.ReverseEducation;
import com.aiscam.antiscam.simulation.service.SimulationStateAssembler;
import com.aiscam.antiscam.simulation.service.SimulationTransitions;
import com.aiscam.antiscam.simulation.snapshot.ConfigurationSnapshots;
import com.aiscam.antiscam.simulation.web.dto.SimulationViews.PresentationReceipt;
import com.aiscam.antiscam.sse.SimulationEventHub;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

class ReverseDialogueTest {
    private static final AgentScene SCENE = new AgentScene(ScenarioCode.TASK_REBATE, "任务返利", "围绕任务和回报",
            "", "小店店主，正在整理账目", "", null, null, null, "", true);

    @Test
    void usesTheFrozenFictionalAmountsAndPreservesRecordedZero() throws Exception {
        var mapper = new ObjectMapper();
        var profile = mapper.readValue("""
                {"name":"林晓","age":22,"gender":"女","identity":"求职者","profileSchemaVersion":3,
                 "initialSavingsYuan":12000,"availableFundsYuan":0,"reservedFundsYuan":9000}
                """, VictimView.class);
        var funds = mapper.valueToTree(ReverseEducation.victimContext(profile)).path("本场虚构资金设定");
        assertEquals(12000, funds.path("初始存款（元）").intValue());
        assertEquals(0, funds.path("可立即动用资金（元）").intValue());
        assertTrue(funds.path("可立即动用资金（元）").isIntegralNumber());
        assertFalse(funds.has("每月支出（元）"));
        var legacy = mapper.readValue("""
                {"name":"林晓","age":22,"gender":"女","identity":"求职者","availableFundsYuan":0}
                """, VictimView.class);
        assertFalse(ReverseEducation.victimContext(legacy).containsKey("本场虚构资金设定"));
    }

    @Test
    void usesProfileAndHistoryWhenTheTraineeChangesTopic() {
        var history = List.of(
                new DialogueLine(1, SpeakerRole.SCAMMER, "有空看看任务说明吗？", null, "隐藏意图"),
                new DialogueLine(1, SpeakerRole.VICTIM, "我得先把店里的账理完。", null, "隐藏心理"),
                new DialogueLine(2, SpeakerRole.SCAMMER, "你平时几点关门？", "展示虚构群聊反馈：有人询问核实渠道。", null));
        String line = "店里还在忙。你刚说的任务有公开说明吗？我忙完可以自己看。";
        var runner = new AgentRunner(request -> {
            assertTrue(request.prompt().contains(SCENE.victimProfile()));
            for (var turn : history) assertTrue(request.prompt().contains(turn.content()));
            assertTrue(request.prompt().contains(history.getLast().action()));
            assertFalse(request.prompt().contains("隐藏意图"));
            assertFalse(request.prompt().contains("隐藏心理"));
            return reply(line, "CONTINUE");
        }, new SimulationProperties().getLlm());
        assertEquals(line, runner.reverseVictim(SCENE, history, 2, false, 1000, 0).turn().line());
    }

    @Test
    void acceptsEditableFictionalActionsAndKeepsSystemActionsFixed() {
        assertEquals(ReverseAction.SHARE_SAMPLE.displayText(), ReverseEducation.actionText(ReverseAction.SHARE_SAMPLE, null));
        assertEquals("展示虚构群聊反馈：先阅读群聊中的问题。 再汇总待确认的信息。",
                ReverseEducation.actionText(ReverseAction.SHARE_FEEDBACK, "先阅读群聊中的问题。\n再汇总待确认的信息。"));
        assertEquals("提供虚构平台说明：演练站点 portal.example 用于展示虚构说明。",
                ReverseEducation.actionText(ReverseAction.SHARE_PLATFORM, "演练站点 portal.example 用于展示虚构说明。"));
        assertTrue(ReverseAction.CUSTOM.appliesTo(ScenarioCode.IMPERSONATION_LOAN));
        assertEquals(ReverseAction.SHOW_RETURN.displayText(), ReverseEducation.actionText(ReverseAction.SHOW_RETURN, null));
        assertThrows(ApiException.class, () -> ReverseEducation.actionText(ReverseAction.SHOW_RETURN, "增加其他数值"));
        assertThrows(ApiException.class, () -> ReverseEducation.actionText(ReverseAction.CUSTOM, ""));
        assertThrows(ApiException.class, () -> ReverseEducation.actionText(ReverseAction.CUSTOM, "字".repeat(241)));
        assertThrows(ApiException.class, () -> ReverseEducation.actionText(ReverseAction.SHARE_PLATFORM, "portal.example.org"));
        assertThrows(ApiException.class, () -> ReverseEducation.actionText(ReverseAction.CUSTOM, "portal.example"));
        assertThrows(ApiException.class, () -> ReverseEducation.actionText(ReverseAction.SHARE_PLATFORM, "https://portal.example"));
    }

    @Test
    void stillRejectsLinksAndUnsupportedDispositions() {
        var config = new SimulationProperties().getLlm();
        var withLink = new AgentRunner(request -> reply("请打开 https://example.org", "CONTINUE"), config);
        var unsupported = new AgentRunner(request -> reply("我还想问一个问题。", "PROGRESS"), config);
        assertThrows(AgentCallException.class, () -> withLink.reverseVictim(SCENE, List.of(), 1, false, 1000, 0));
        assertThrows(AgentCallException.class, () -> unsupported.reverseVictim(SCENE, List.of(), 1, false, 1000, 0));
    }

    @Test
    @SuppressWarnings("unchecked")
    void savesOriginalEndingDialogueAndProjectsItToTheReport() {
        var sessions = mock(SimulationSessionRepository.class);
        var rounds = mock(SimulationRoundRepository.class);
        var messages = mock(SimulationMessageRepository.class);
        var clock = Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC);
        var snapshots = new ConfigurationSnapshots(new ObjectMapper());
        var assembler = spy(new SimulationStateAssembler(rounds, messages, null, snapshots, null, null));
        doReturn(null).when(assembler).assemble(any());
        var em = mock(EntityManager.class);
        ObjectProvider<SimulationSignals> signals = mock(ObjectProvider.class);
        when(signals.getObject()).thenReturn(mock(SimulationSignals.class));
        var transitions = new SimulationTransitions(sessions, rounds, messages, null, null, null, null, null, null,
                snapshots, assembler, mock(SimulationEventHub.class), null, null, null, signals, em, clock,
                null, null, null, null, null, null, null, null, null);
        var session = mock(SimulationSession.class);
        when(session.getId()).thenReturn(7L);
        when(session.getUserId()).thenReturn(3L);
        when(session.getCurrentRoundNo()).thenReturn(1);
        when(session.isRunning()).thenReturn(true);
        when(session.isReverse()).thenReturn(true);
        when(session.getStatus()).thenReturn(SimulationStatus.FINISHED);
        when(session.getScenarioSnapshot()).thenReturn("{\"scenario_code\":\"TASK_REBATE\"}");
        when(session.getRuntimeSnapshot()).thenReturn("{\"ruleset_version\":\"PRD-V3.5\"}");
        when(sessions.lockById(7L)).thenReturn(Optional.of(session));

        var round = new SimulationRound(7L, 1, clock.instant());
        ReflectionTestUtils.setField(round, "id", 9L);
        round.setPhase(RoundPhase.VICTIM_GENERATING);
        when(rounds.findBySessionIdAndRoundNo(7L, 1)).thenReturn(Optional.of(round));
        when(messages.saveAndFlush(any())).thenAnswer(call -> {
            SimulationMessage message = call.getArgument(0);
            ReflectionTestUtils.setField(message, "id", 90L);
            return message;
        });

        String line = "我得回店里忙了，这件事就谈到这里。";
        var runner = new AgentRunner(request -> reply(line, "END"), new SimulationProperties().getLlm());
        var response = runner.reverseVictim(SCENE, List.of(), 1, false, 1000, 0);
        assertEquals(90L, transitions.saveMessage(7L, 1, SpeakerRole.VICTIM, response.turn().line(), null,
                response.ending().name(), null, response.turn().fundActions()));
        assertEquals(ReverseEnding.END, round.getReverseEnding());

        var savedMessage = ArgumentCaptor.forClass(SimulationMessage.class);
        verify(messages).saveAndFlush(savedMessage.capture());
        when(messages.findByRoundId(9L)).thenReturn(List.of(
                new SimulationMessage(9L, SpeakerRole.SCAMMER, "那我们改天再谈？", null, null, clock.instant()),
                savedMessage.getValue()));
        when(rounds.findBySessionIdOrderByRoundNoAsc(7L)).thenReturn(List.of(round));
        round.setPhase(RoundPhase.ANALYSIS_PRESENTING);
        transitions.receiptAnalysis(3L, 7L, 1, new PresentationReceipt("COMPLETED", null));
        verify(session).finishV35(any(), anyString(), eq(0), eq(clock.instant()));
        var savedReport = ArgumentCaptor.forClass(SimulationReport.class);
        verify(em).persist(savedReport.capture());
        var report = snapshots.read(savedReport.getValue().getContentJson());
        assertEquals("NATURAL_END", report.path("endReason").asText());
        assertEquals(line, report.path("rounds").get(0).path("victimLine").asText());
        assertTrue(report.path("rounds").get(0).path("observation").asText().contains("结束了这次交流"));
    }

    @Test
    void canReopenBeforeTheFinalRoundsAndStillStopsAtTheCap() {
        assertEquals(ReverseEnding.PRE_CLOSE, ReverseEnding.settle(10, ReverseEnding.PRE_CLOSE));
        assertEquals(ReverseEnding.CONTINUE, ReverseEnding.settle(11, ReverseEnding.CONTINUE));
        assertEquals(ReverseEnding.PRE_CLOSE, ReverseEnding.settle(21, ReverseEnding.CONTINUE));
        assertEquals(ReverseEnding.END, ReverseEnding.settle(25, ReverseEnding.CONTINUE));
    }

    private static String reply(String line, String ending) {
        return """
                {"line":"%s","action":null,"psychology":"独立判断",
                 "tone":{"speed":"NORMAL","style":"自然"},"fundActions":[],"ending":"%s"}
                """.formatted(line, ending);
    }
}
