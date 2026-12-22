package com.aiscam.antiscam.simulation.service;

import static com.aiscam.antiscam.common.time.UtcTime.format;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.media.TempAudioStore;
import com.aiscam.antiscam.report.service.ReportViewMapper;
import com.aiscam.antiscam.report.rules.ReportEligibility;
import com.aiscam.antiscam.simulation.domain.*;
import com.aiscam.antiscam.simulation.web.dto.SimulationViews;
import com.aiscam.antiscam.simulation.snapshot.ConfigurationSnapshots;
import com.aiscam.antiscam.simulation.web.dto.SimulationViews.*;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** The only place a SimulationState is built; HTTP responses and SSE frames share it. Call inside a transaction. */
@Component
public class SimulationStateAssembler {
    private final SimulationRoundRepository rounds;
    private final SimulationMessageRepository messages;
    private final SimulationReportRepository reports;
    private final ConfigurationSnapshots snapshots;
    private final TempAudioStore audio;
    private final java.time.Clock clock;
    private final SimulationTrustEventRepository trustEvents;
    private final FundFlowRepository fundFlows;
    private final InterventionStateAssembler interventions;
    private final com.aiscam.antiscam.video.service.VideoService videoService;

    public SimulationStateAssembler(SimulationRoundRepository rounds, SimulationMessageRepository messages,
            SimulationReportRepository reports, ConfigurationSnapshots snapshots, TempAudioStore audio,
            SimulationTrustEventRepository trustEvents) {
        this(rounds, messages, reports, snapshots, audio, trustEvents, null, null);
    }

    public SimulationStateAssembler(SimulationRoundRepository rounds, SimulationMessageRepository messages,
            SimulationReportRepository reports, ConfigurationSnapshots snapshots, TempAudioStore audio,
            SimulationTrustEventRepository trustEvents, InterventionStateAssembler interventions) {
        this(rounds, messages, reports, snapshots, audio, trustEvents, interventions, null);
    }

    public SimulationStateAssembler(SimulationRoundRepository rounds, SimulationMessageRepository messages,
            SimulationReportRepository reports, ConfigurationSnapshots snapshots, TempAudioStore audio,
            SimulationTrustEventRepository trustEvents, InterventionStateAssembler interventions,
            com.aiscam.antiscam.video.service.VideoService videoService) {
        this(rounds, messages, reports, snapshots, audio, trustEvents, interventions, videoService, java.time.Clock.systemUTC(), null);
    }

    @Autowired
    public SimulationStateAssembler(SimulationRoundRepository rounds, SimulationMessageRepository messages,
            SimulationReportRepository reports, ConfigurationSnapshots snapshots, TempAudioStore audio,
            SimulationTrustEventRepository trustEvents, InterventionStateAssembler interventions,
            com.aiscam.antiscam.video.service.VideoService videoService, java.time.Clock clock, FundFlowRepository fundFlows) {
        this.clock = clock;
        this.interventions = interventions;
        this.videoService = videoService;
        this.rounds = rounds;
        this.messages = messages;
        this.reports = reports;
        this.snapshots = snapshots;
        this.audio = audio;
        this.trustEvents = trustEvents;
        this.fundFlows = fundFlows;
    }

    public State assemble(SimulationSession s) {
        List<SimulationRound> all = rounds.findBySessionIdOrderByRoundNoAsc(s.getId());
        SimulationRound current = all.stream().filter(r -> r.getRoundNo() == s.getCurrentRoundNo()).findFirst().orElse(null);
        Integer latestRisk = all.stream().filter(SimulationRound::hasAnalysis)
                .max(Comparator.comparingInt(SimulationRound::getRoundNo)).map(SimulationRound::getRiskScore).orElse(null);
        String nextAction = null;
        if (current != null && current.getReadingUntil() != null) {
            if (s.getStatus() == SimulationStatus.FINISHED) nextAction = "REPORT";
            else if (s.isRunning() && current.getPhase() == RoundPhase.COMPLETE) nextAction = "NEXT_ROUND";
        }
        Outcome outcome = s.getStatus() == SimulationStatus.FINISHED ? outcome(s) : null;
        Interruption interruption = interruption(s);
        ReportSummary report = s.isReverse() && s.isRunning() ? null : reportView(s).report();
        var configuration = snapshots.toConfigurationView(s.getScenarioSnapshot(), s.getScammerSnapshot(), s.getVictimSnapshot());
        return new State(s.getId().toString(), s.getStatus().name(), Long.toString(s.getStateVersion()), format(s.getStartedAt()),
                format(s.getDeadlineAt()), format(s.getEndedAt()), s.getCurrentRoundNo(),
                s.isReverse() ? ReverseEducation.configuration(configuration,
                        snapshots.communityExperienceId(s.getScenarioSnapshot()) != null) : configuration,
                current == null ? null : liveRound(s, current), s.isReverse() ? null : latestRisk, outcome, interruption,
                current == null ? null : format(current.getReadingUntil()), nextAction, s.isPaused(), format(s.getPausedAt()),
                s.getPausedTotalMs(), report, s.isReverse() ? reverseFunds() : Funds.from(s, false, snapshots.fundsV3(s)),
                s.getWinner(), s.isReverse() ? null : s.getFinalTrustScore(),
                s.isAdminTest() && interventions != null ? interventions.assemble(s, interventions.currentDraft(s)) : null,
                s.isReverse() ? 0 : snapshots.sceneRuleCount(s.getSceneRuleSnapshot()), reverseInputState(s, current, all));
    }

    private ReverseInputState reverseInputState(SimulationSession session, SimulationRound round, List<SimulationRound> all) {
        if (!session.isReverse()) return null;
        Long delay = null;
        List<LiveMessage> previousMessages = List.of();
        if (session.isRunning() && !session.isPaused() && round != null && round.getPhase() == RoundPhase.WAITING_USER_INPUT
                && round.getReverseHintAt() != null && (round.getRoundNo() == 1 || !round.isReverseHintClaimed())
                && !round.isReverseInputStarted()) {
            delay = Math.max(0, round.getReverseHintAt().toEpochMilli() - clock.millis());
        }
        if (session.isRunning() && round != null && round.getRoundNo() > 1) {
            previousMessages = all.stream()
                    .filter(r -> r.getRoundNo() == round.getRoundNo() - 1 && r.getPhase() == RoundPhase.COMPLETE)
                    .findFirst().map(previous -> messages.findByRoundId(previous.getId()).stream()
                            .filter(m -> m.getPresentationStatus() == PresentationStatus.COMPLETED)
                            .map(m -> message(session, m, previous.getRoundNo())).toList()).orElseGet(List::of);
        }
        var demo = ReverseEducation.demo(all.isEmpty() ? List.of()
                : messages.findByRoundIdInAndSpeakerRoleAndActionTextIsNotNull(
                        all.stream().map(SimulationRound::getId).toList(), SpeakerRole.SCAMMER));
        return new ReverseInputState(delay, clock.millis(), previousMessages, demo);
    }

    private Funds reverseFunds() {
        return new Funds(false, null, null, null, null, null, null, null, null);
    }

    public ReverseReport reverseReport(SimulationSession s) {
        var completed = rounds.findBySessionIdOrderByRoundNoAsc(s.getId()).stream()
                .filter(r -> r.getPhase() == RoundPhase.COMPLETE).map(r -> {
                    var lines = messages.findByRoundId(r.getId());
                    var trainee = lines.stream().filter(m -> m.getSpeakerRole() == SpeakerRole.SCAMMER).findFirst().orElseThrow();
                    String victim = lines.stream().filter(m -> m.getSpeakerRole() == SpeakerRole.VICTIM)
                            .findFirst().orElseThrow().getContent();
                    String observation = ReverseEducation.lesson(r.getRoundNo(), r.getReverseEnding())
                            + " " + reverseObservation(s);
                    return new ReverseReportRound(r.getRoundNo(), trainee.getContent(), publicReply(victim), observation, trainee.getActionText());
                }).toList();
        boolean finished = s.getStatus() == SimulationStatus.FINISHED;
        String reason = finished ? s.getCurrentRoundNo() == ReverseEnding.MAX_ROUNDS ? "ROUND_CAP" : "NATURAL_END"
                : s.getInterruptionCode().name();
        return new ReverseReport(finished ? "FULL" : "PARTIAL", completed.size(), reason, completed, reverseFunds(), List.of());
    }

    private com.aiscam.antiscam.content.domain.ScenarioCode reverseScenario(SimulationSession s) {
        return com.aiscam.antiscam.content.domain.ScenarioCode.valueOf(
                snapshots.read(s.getScenarioSnapshot()).path("scenario_code").asText());
    }

    private static String publicReply(String line) {
        return ReverseEducation.safeReply(line) ? line : "此回应无法呈现。";
    }

    public SessionStateData sessionState(SimulationSession s) {
        return new SessionStateData(assemble(s), reportView(s));
    }

    public boolean reportEligible(SimulationSession s) {
        // An old session whose own rules never produced a report is ineligible, but a report row that really exists
        // must stay readable: new eligibility rules never hide a saved legacy report.
        return ReportEligibility.isEligible(s, rounds.countBySessionIdAndPhase(s.getId(),RoundPhase.COMPLETE))
                || (s.getStatus() != SimulationStatus.RUNNING && reports.existsById(s.getId()));
    }

    public static Ending ending(SimulationSession s) {
        if (!ReportEligibility.isBusinessEnd(s) || !ReportEligibility.supportsBusinessReport(s)) return null;
        String display=switch(s.getInterruptionCode()) {
            case USER_EXIT -> "用户离开"; case FUNDS_EXHAUSTED -> "资金不足结束"; case CHARACTER_EXIT -> "角色离开";
            default -> throw new IllegalStateException("Not a business ending");
        };
        return new Ending(s.getInterruptionCode().name(),display,ReportEligibility.endingReason(s));
    }

    public ReportView reportView(SimulationSession s) {
        if (s.isReverse()) {
            var row = reports.findById(s.getId()).orElse(null);
            if (row == null) return new ReportView(s.getId().toString(), s.getStatus().name(), null,
                    s.isRunning() ? "SIMULATION_RUNNING" : "NO_DIALOGUE", null, null, List.of(), null,
                    null, null, null, "REVERSE");
            ReverseReport reverse = reverseReport(s);
            return new ReportView(s.getId().toString(), s.getStatus().name(), ReportViewMapper.summary(row), null,
                    outcome(s), null, List.of(), null, ending(s), null, reverse, "REVERSE");
        }
        boolean eligible=reportEligible(s);
        boolean partial = ReportEligibility.isV4WatchPartial(s);
        com.aiscam.antiscam.video.web.VideoViews.Video video = videoOf(s);
        var savedRounds = eligible ? rounds.findBySessionIdOrderByRoundNoAsc(s.getId()) : List.<SimulationRound>of();
        List<RiskPoint> series = eligible && !partial
                ? savedRounds.stream().filter(SimulationRound::hasAnalysis)
                        .map(r -> new RiskPoint(r.getRoundNo(), r.getRiskScore(), trustChange(s, r.getRoundNo()))).toList()
                : List.of();
        String unavailable = eligible ? null : s.getStatus()==SimulationStatus.RUNNING ? "SIMULATION_RUNNING"
                : ReportEligibility.isLegacyExit(s) ? "LEGACY_NO_REPORT"
                : partial || ReportEligibility.isBusinessEnd(s) ? "NO_DIALOGUE" : "TECHNICAL_INTERRUPT";
        if (unavailable != null) return new ReportView(s.getId().toString(), s.getStatus().name(), null, unavailable,
                null, null, series, null, ending(s), video);
        var row = reports.findById(s.getId()).orElseThrow(() -> ApiException.dataInconsistent("记录状态异常，请稍后重试"));
        var report = ReportViewMapper.summary(row);
        var narrative = partial ? savedRounds.stream().filter(r -> r.getPhase() == RoundPhase.COMPLETE).toList() : savedRounds;
        com.aiscam.antiscam.agent.AgentModels.ReportData content = null;
        if (row.getStatus() == ReportStatus.SUCCEEDED) {
            if (row.getContentSchemaVersion() >= 2) {
                var byRound = new java.util.HashMap<Long,List<SimulationMessage>>();
                for (var round : narrative) byRound.put(round.getId(),messages.findByRoundId(round.getId()));
                if (row.getContentSchemaVersion() == 4) content = ReportViewMapper.contentV4(row.getContentJson(),
                        s.getOutcomeCode() == null ? null : com.aiscam.antiscam.report.service.ReportContextAssembler.outcomeText(s,savedRounds),
                        com.aiscam.antiscam.agent.AgentModels.ReportFundsSummaryV3.from(s),
                        com.aiscam.antiscam.report.service.ReportContextAssembler.quotes(narrative,byRound),
                        s.getWinner(), s.getFinalTrustScore(), partial);
                else if (row.getContentSchemaVersion() == 3) content = ReportViewMapper.contentV3(row.getContentJson(),
                        s.getOutcomeCode() == null ? null : com.aiscam.antiscam.report.service.ReportContextAssembler.outcomeText(s,savedRounds),
                        com.aiscam.antiscam.agent.AgentModels.ReportFundsSummaryV3.from(s),
                        com.aiscam.antiscam.report.service.ReportContextAssembler.quotes(savedRounds,byRound));
                else content = ReportViewMapper.contentV2(row.getContentJson(),s.getOutcomeCode().displayText(),
                        com.aiscam.antiscam.agent.AgentModels.ReportFundsSummary.from(s),
                        com.aiscam.antiscam.report.service.ReportContextAssembler.quotes(savedRounds,byRound));
            } else {
                content = ReportViewMapper.content(row.getContentJson(),savedRounds.size(),s.getOutcomeCode().displayText());
            }
        }
        var completion = partial ? partialCompletion(s, savedRounds, narrative.size()) : null;
        return new ReportView(s.getId().toString(), s.getStatus().name(), report, null, outcome(s), content, series,
                content == null ? null : row.getContentSchemaVersion(), ending(s), video, null, null, completion);
    }

    private WatchReportCompletion partialCompletion(SimulationSession session, List<SimulationRound> savedRounds, int completeRounds) {
        var roundNumbers = new java.util.HashMap<Long, Integer>();
        for (var round : savedRounds) roundNumbers.put(round.getId(), round.getRoundNo());
        var flows = fundFlows.findBySessionIdOrderBySequenceNoAsc(session.getId()).stream()
                .filter(flow -> flow.getFlowType() != FundFlowType.RESERVE_RELEASE)
                .map(flow -> new SimulationViews.FundFlow(flow.getSequenceNo(), roundNumbers.get(flow.getRoundId()),
                        flow.getMessageId() == null ? null : flow.getMessageId().toString(),
                        flow.getFlowType().name(), flow.getPurpose().name(), flow.getAmountYuan(),
                        flow.getBalanceAfterYuan(), null, format(flow.getOccurredAt()))).toList();
        return new WatchReportCompletion("PARTIAL", completeRounds, session.getInterruptionCode().name(), flows);
    }

    /** Read-only final-cut projection shared by the summary report and the history detail. */
    public com.aiscam.antiscam.video.web.VideoViews.Video videoOf(SimulationSession s) {
        return videoService == null ? null : videoService.viewForSession(s.getId()).orElse(null);
    }

    public LiveMessage message(SimulationSession s, SimulationMessage m, int roundNo) {
        String url = null;
        Long duration = null;
        List<AudioSegment> segments = null;
        boolean reverseVictim = s.isReverse() && m.getSpeakerRole() == SpeakerRole.VICTIM;
        if (s.isRunning() && m.getPresentationStatus() == PresentationStatus.PRESENTING
                && (!reverseVictim || ReverseEducation.safeReply(m.getContent()))) {
            var meta = audio.meta(s.getId(), m.getId());
            if (meta.isPresent()) {
                url = "/anti.scam/v1/simulations/" + s.getId() + "/messages/" + m.getId() + "/audio";
                duration = meta.get().durationMs();
                segments = meta.get().segments().stream()
                        .map(a -> new AudioSegment(a.startMs(), a.endMs(), a.charStart(), a.charEnd())).toList();
            }
        }
        return new LiveMessage(m.getId().toString(), roundNo, m.getSpeakerRole().name(),
                reverseVictim ? publicReply(m.getContent()) : m.getContent(), reverseVictim ? null : m.getActionText(),
                m.getPresentationStatus().name(), format(m.getPresentationCompletedAt()), m.getPresentationErrorCode(),
                format(m.getCreatedAt()), url, duration, segments);
    }

    public Analysis analysis(SimulationSession s, SimulationRound r) {
        if (!r.hasAnalysis()) return null;
        if (s.isReverse()) {
            return new Analysis("防范观察", ReverseEducation.lesson(r.getRoundNo(), r.getReverseEnding()),
                    reverseObservation(s), null, null, null,
                    format(r.getAnalysisSavedAt()), format(r.getAnalysisPresentedAt()), null, null, null);
        }
        return new Analysis(r.getFraudStage(), r.getSpeechAnalysis(), r.getMethodAnalysis(), r.getVictimPsychology(),
                r.getRiskScore(), r.getRiskReason(), format(r.getAnalysisSavedAt()), format(r.getAnalysisPresentedAt()),
                trustChange(s, r.getRoundNo()), r.getMethodShort(), r.getIntentShort());
    }

    private String reverseObservation(SimulationSession s) {
        return snapshots.communityExperienceId(s.getScenarioSnapshot()) == null
                ? ReverseEducation.observation(reverseScenario(s)) : ReverseEducation.communityObservation();
    }

    private TrustChange trustChange(SimulationSession s, int roundNo) {
        if (s.getInitialTrustScore() == null) return null;
        int before = s.getInitialTrustScore();
        int after = before;
        for (var event : trustEvents.findBySessionIdOrderByIdAsc(s.getId())) {
            if (event.getRoundNo() > roundNo) continue;
            if (event.getRoundNo() < roundNo) before = event.getScoreAfter();
            after = event.getScoreAfter();
        }
        return new TrustChange(before, after, after - before);
    }

    public RoundStarted roundStarted(SimulationSession s, SimulationRound r) {
        return new RoundStarted(r.getRoundNo(), r.getPhase().name(), format(r.getCreatedAt()), format(s.getDeadlineAt()));
    }

    private LiveRound liveRound(SimulationSession s, SimulationRound r) {
        var list = messages.findByRoundId(r.getId()).stream()
                .sorted(Comparator.comparing(m -> m.getSpeakerRole().ordinal()))
                .map(m -> message(s, m, r.getRoundNo())).toList();
        return new LiveRound(r.getRoundNo(), r.getPhase().name(), list.size() == 2, r.getPhase() == RoundPhase.COMPLETE, list,
                analysis(s, r), format(r.getReadingUntil()));
    }

    public Outcome outcome(SimulationSession s) {
        if (s.getStatus() != SimulationStatus.FINISHED) return null;
        if (s.isReverse()) return new Outcome(s.getOutcomeCode().name(), "SCAMMER".equals(s.getWinner()) ? "你赢了" : "你输了",
                "虚构演练结果", null, null, null, null, s.getWinner(), null);
        boolean v2 = ConfigurationSnapshots.trustV2(s);
        var round = s.getOutcomeCode().isV12() || v2 ? rounds.findBySessionIdAndRoundNo(s.getId(), s.getCurrentRoundNo()).orElse(null) : null;
        String display = v2 ? com.aiscam.antiscam.simulation.rules.OutcomeRules.displayV2(s.getOutcomeCode(),
                round != null && round.isGoalAchieved(), round != null && round.isActualFraudOccurred() && round.isCooperationStopped())
                : s.getOutcomeCode().displayText();
        return new Outcome(s.getOutcomeCode().name(), display, ReportViewMapper.text(s.getOutcomeReason()),
                s.getLimitReason() == null ? null : s.getLimitReason().name(),
                round == null ? null : round.isGoalAchieved(),
                round == null ? null : round.isActualFraudOccurred() && round.isCooperationStopped(),
                s.getOutcomeCode().isV12() || v2 ? s.getActualLossYuan() : null,
                s.getWinner(), s.getFinalTrustScore());
    }

    public static Interruption interruption(SimulationSession s) {
        return s.getStatus() == SimulationStatus.INTERRUPTED
                ? new Interruption(s.getInterruptionCode().name(), s.getInterruptionDetail()) : null;
    }
}
