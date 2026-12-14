package com.aiscam.antiscam.simulation.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "simulation_round")
public class SimulationRound {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "session_id", nullable = false)
    private Long sessionId;
    @Column(name = "round_no", nullable = false, columnDefinition = "tinyint unsigned")
    private Integer roundNo;
    @Enumerated(EnumType.STRING) @Column(name = "phase", nullable = false, length = 32)
    private RoundPhase phase;
    @Column(name = "fraud_stage", columnDefinition = "text")
    private String fraudStage;
    @Column(name = "speech_analysis", columnDefinition = "text")
    private String speechAnalysis;
    @Column(name = "method_analysis", columnDefinition = "text")
    private String methodAnalysis;
    @Column(name = "method_short", columnDefinition = "varchar(32)")
    private String methodShort;
    @Column(name = "intent_short", columnDefinition = "varchar(120)")
    private String intentShort;
    @Column(name = "victim_psychology", columnDefinition = "text")
    private String victimPsychology;
    @Column(name = "risk_score", columnDefinition = "tinyint unsigned")
    private Integer riskScore;
    @Column(name = "risk_reason", columnDefinition = "text")
    private String riskReason;
    @Column(name = "actual_fraud_occurred", columnDefinition = "tinyint unsigned")
    private Integer actualFraudOccurred;
    @Column(name = "goal_achieved", columnDefinition = "tinyint unsigned")
    private Integer goalAchieved;
    @Column(name = "cooperation_stopped", columnDefinition = "tinyint unsigned")
    private Integer cooperationStopped;
    @Column(name = "evidence_json", columnDefinition = "json")
    private String evidenceJson;
    @Column(name = "victim_guidance_json", columnDefinition = "json")
    private String victimGuidanceJson;
    @Enumerated(EnumType.STRING) @Column(name = "candidate_outcome", length = 24)
    private OutcomeCode candidateOutcome;
    @Column(name = "candidate_reason", columnDefinition = "text")
    private String candidateReason;
    @Column(name = "analysis_saved_at", columnDefinition = "datetime(3)")
    private Instant analysisSavedAt;
    @Column(name = "analysis_presented_at", columnDefinition = "datetime(3)")
    private Instant analysisPresentedAt;
    @Column(name = "reading_until", columnDefinition = "datetime(3)")
    private Instant readingUntil;
    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "datetime(3)")
    private Instant createdAt;

    @Column(name = "round_paid_yuan", nullable = false, columnDefinition = "int unsigned")
    private int roundPaidYuan;
    @Column(name = "round_refunded_yuan", nullable = false, columnDefinition = "int unsigned")
    private int roundRefundedYuan;
    @Column(name = "round_rewarded_yuan", nullable = false, columnDefinition = "int unsigned")
    private int roundRewardedYuan;
    @Column(name = "round_reserve_released_yuan", nullable = false, columnDefinition = "int unsigned")
    private int roundReserveReleasedYuan;
    @Column(name = "round_balance_yuan", nullable = false, columnDefinition = "int unsigned")
    private int roundBalanceYuan;
    @Column(name = "round_actual_loss_yuan", nullable = false, columnDefinition = "int unsigned")
    private int roundActualLossYuan;
    @Column(name = "additional_payment_count_total", nullable = false, columnDefinition = "smallint unsigned")
    private int additionalPaymentCountTotal;

    protected SimulationRound() {}

    public SimulationRound(long sessionId, int roundNo, Instant now) {
        this(sessionId, roundNo, now, new FundsSummary(0, 0, 0, 0, 0, 0, 0));
    }

    public SimulationRound(long sessionId, int roundNo, Instant now, FundsSummary funds) {
        this.roundBalanceYuan = funds.availableBalanceYuan();
        this.roundActualLossYuan = funds.actualLossYuan();
        this.additionalPaymentCountTotal = funds.additionalPaymentCount();
        this.sessionId = sessionId;
        this.roundNo = roundNo;
        this.phase = RoundPhase.SCAMMER_GENERATING;
        this.createdAt = now;
    }

    public int getRoundPaidYuan() { return roundPaidYuan; }
    public int getRoundRewardedYuan() { return roundRewardedYuan; }
    public int getRoundRefundedYuan() { return roundRefundedYuan; }
    public int getRoundReserveReleasedYuan() { return roundReserveReleasedYuan; }
    public int getRoundBalanceYuan() { return roundBalanceYuan; }
    public int getRoundActualLossYuan() { return roundActualLossYuan; }
    public int getAdditionalPaymentCountTotal() { return additionalPaymentCountTotal; }

    public Long getId() { return id; }
    @Column(name = "input_request_key", columnDefinition = "char(36)")
    private String inputRequestKey;
    @Column(name = "reverse_input_started", nullable = false)
    private boolean reverseInputStarted;
    @Column(name = "reverse_hint_claimed", nullable = false)
    private boolean reverseHintClaimed;
    @Column(name = "reverse_hint_at", columnDefinition = "datetime(3)")
    private Instant reverseHintAt;
    @Enumerated(EnumType.STRING) @Column(name = "reverse_ending", length = 12)
    private ReverseEnding reverseEnding;

    public void openReverseInput(Instant now) {
        phase = RoundPhase.WAITING_USER_INPUT;
        reverseHintAt = roundNo <= 3 ? now.plusSeconds(roundNo == 1 ? 0 : 20) : null;
    }

    public String getInputRequestKey() { return inputRequestKey; }
    public void acceptReverseInput(String requestKey) { inputRequestKey = requestKey; phase = RoundPhase.SCAMMER_PRESENTING; }
    public boolean isReverseInputStarted() { return reverseInputStarted; }
    public void markReverseInputStarted() { reverseInputStarted = true; }
    public boolean isReverseHintClaimed() { return reverseHintClaimed; }
    public void claimReverseHint() { reverseHintClaimed = true; }
    public Instant getReverseHintAt() { return reverseHintAt; }
    public void resumeReverseHint(Instant pausedAt, Instant now) {
        if (roundNo > 1 && reverseHintAt != null && reverseHintAt.isAfter(pausedAt))
            reverseHintAt = now.plus(java.time.Duration.between(pausedAt, reverseHintAt));
    }
    public ReverseEnding getReverseEnding() { return reverseEnding; }
    public void setReverseEnding(ReverseEnding ending) { this.reverseEnding = ending; }

    public long getSessionId() { return sessionId; }
    public int getRoundNo() { return roundNo; }
    public RoundPhase getPhase() { return phase; }
    public String getFraudStage() { return fraudStage; }
    public String getSpeechAnalysis() { return speechAnalysis; }
    public String getMethodAnalysis() { return methodAnalysis; }
    public String getMethodShort() { return methodShort; }
    public String getIntentShort() { return intentShort; }
    public String getVictimPsychology() { return victimPsychology; }
    public Integer getRiskScore() { return riskScore; }
    public String getRiskReason() { return riskReason; }
    public boolean isActualFraudOccurred() { return actualFraudOccurred != null && actualFraudOccurred == 1; }
    public boolean isGoalAchieved() { return goalAchieved != null && goalAchieved == 1; }
    public boolean isCooperationStopped() { return cooperationStopped != null && cooperationStopped == 1; }
    public String getEvidenceJson() { return evidenceJson; }
    public String getVictimGuidanceJson() { return victimGuidanceJson; }
    public void setVictimGuidanceJson(String value) { victimGuidanceJson = value; }
    public OutcomeCode getCandidateOutcome() { return candidateOutcome; }
    public String getCandidateReason() { return candidateReason; }
    public Instant getAnalysisSavedAt() { return analysisSavedAt; }
    public Instant getAnalysisPresentedAt() { return analysisPresentedAt; }
    public Instant getReadingUntil() { return readingUntil; }
    public Instant getCreatedAt() { return createdAt; }
    public boolean hasAnalysis() { return analysisSavedAt != null; }

    public void applyFunds(FundApplication application) {
        for (var p : application.postings()) {
            switch (p.type()) {
                case PAYMENT -> roundPaidYuan += p.amountYuan();
                case REFUND -> roundRefundedYuan += p.amountYuan();
                case REWARD -> roundRewardedYuan += p.amountYuan();
                case RESERVE_RELEASE -> roundReserveReleasedYuan += p.amountYuan();
            }
        }
        roundBalanceYuan = application.after().availableBalanceYuan();
        roundActualLossYuan = application.after().actualLossYuan();
        additionalPaymentCountTotal = application.after().additionalPaymentCount();
    }

    public void setPhase(RoundPhase phase) { this.phase = phase; }

    public void saveAnalysis(String fraudStage, String speechAnalysis, String methodAnalysis, String victimPsychology,
            int riskScore, String riskReason, boolean actualFraud, boolean goal, boolean stopped, String evidenceJson,
            OutcomeCode candidateOutcome, String candidateReason, Instant now) {
        saveAnalysis(fraudStage, speechAnalysis, methodAnalysis, null, null, victimPsychology, riskScore, riskReason,
                actualFraud, goal, stopped, evidenceJson, candidateOutcome, candidateReason, now);
    }

    /**
     * V1.4 saves the short narration fields next to the complete analyses. The full texts stay the only source for
     * reports and history; the shorts are the real-time three-column card only.
     */
    public void saveAnalysis(String fraudStage, String speechAnalysis, String methodAnalysis, String methodShort,
            String intentShort, String victimPsychology, int riskScore, String riskReason, boolean actualFraud,
            boolean goal, boolean stopped, String evidenceJson, OutcomeCode candidateOutcome, String candidateReason,
            Instant now) {
        this.fraudStage = fraudStage;
        this.speechAnalysis = speechAnalysis;
        this.methodAnalysis = methodAnalysis;
        this.methodShort = methodShort;
        this.intentShort = intentShort;
        this.victimPsychology = victimPsychology;
        this.riskScore = riskScore;
        this.riskReason = riskReason;
        this.actualFraudOccurred = actualFraud ? 1 : 0;
        this.goalAchieved = goal ? 1 : 0;
        this.cooperationStopped = stopped ? 1 : 0;
        this.evidenceJson = evidenceJson;
        this.candidateOutcome = candidateOutcome;
        this.candidateReason = candidateReason;
        this.analysisSavedAt = now;
        this.phase = RoundPhase.ANALYSIS_PRESENTING;
    }

    public void completePresentation(Instant now, Instant readingUntil) {
        this.analysisPresentedAt = now;
        this.readingUntil = readingUntil;
        this.phase = RoundPhase.COMPLETE;
    }

    public void shiftReading(long millis) { if (readingUntil != null) readingUntil = readingUntil.plusMillis(millis); }

    /** V1.4 resume writes the restored stay directly instead of accumulating pause credit. */
    public void setReadingUntil(Instant until) { if (readingUntil != null) readingUntil = until; }

    public void capReading(Instant at) { if (readingUntil != null && readingUntil.isAfter(at)) readingUntil = at; }
}
