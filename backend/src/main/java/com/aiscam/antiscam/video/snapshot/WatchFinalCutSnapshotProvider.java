package com.aiscam.antiscam.video.snapshot;

import com.aiscam.antiscam.config.SimulationProperties;
import com.aiscam.antiscam.content.avatar.AvatarStore;
import com.aiscam.antiscam.media.Mp3Frames;
import com.aiscam.antiscam.media.SentenceSegmenter;
import com.aiscam.antiscam.media.TtsClient;
import com.aiscam.antiscam.simulation.domain.RoundPhase;
import com.aiscam.antiscam.simulation.domain.SimulationMessage;
import com.aiscam.antiscam.simulation.domain.SimulationRound;
import com.aiscam.antiscam.simulation.domain.SimulationSession;
import com.aiscam.antiscam.simulation.domain.SimulationStatus;
import com.aiscam.antiscam.simulation.domain.SpeakerRole;
import com.aiscam.antiscam.simulation.snapshot.ConfigurationSnapshots;
import com.aiscam.antiscam.video.VideoException;
import com.aiscam.antiscam.video.domain.VideoKind;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * WATCH adapter: freezes the completed rounds' final lines into the shared snapshot, then (once the render job runs)
 * synthesizes fresh audio from those exact lines instead of reusing the released temporary voice files.
 */
@Component
@Order(100)
public class WatchFinalCutSnapshotProvider implements FinalCutSnapshotProvider {
    private static final Logger log = LoggerFactory.getLogger(WatchFinalCutSnapshotProvider.class);
    private static final String DEFAULT_SCAMMER_VOICE = "longanyang_v3.1";
    private static final String DEFAULT_VICTIM_VOICE = "anruorou_v3.1";
    private static final Duration AUDIO_BUDGET = Duration.ofMinutes(20);

    private final com.aiscam.antiscam.simulation.domain.SimulationSessionRepository sessions;
    private final com.aiscam.antiscam.simulation.domain.SimulationRoundRepository rounds;
    private final com.aiscam.antiscam.simulation.domain.SimulationMessageRepository messages;
    private final ConfigurationSnapshots configurations;
    private final AvatarStore avatars;
    private final TtsClient tts;
    private final SimulationProperties properties;
    private final ObjectMapper mapper;

    public WatchFinalCutSnapshotProvider(
            com.aiscam.antiscam.simulation.domain.SimulationSessionRepository sessions,
            com.aiscam.antiscam.simulation.domain.SimulationRoundRepository rounds,
            com.aiscam.antiscam.simulation.domain.SimulationMessageRepository messages,
            ConfigurationSnapshots configurations, AvatarStore avatars, TtsClient tts,
            SimulationProperties properties, ObjectMapper mapper) {
        this.sessions = sessions;
        this.rounds = rounds;
        this.messages = messages;
        this.configurations = configurations;
        this.avatars = avatars;
        this.tts = tts;
        this.properties = properties;
        this.mapper = mapper;
    }

    @Override public String mode() { return "WATCH"; }

    @Override public boolean supports(SimulationSession session) { return !session.isReverse(); }

    @Override
    public FinalCutSnapshot snapshot(SimulationSession session, VideoKind kind) {
        if (!supports(session)) throw new IllegalArgumentException("Only WATCH sessions support this snapshot");
        var names = configurations.names(session.getScenarioSnapshot(), session.getScammerSnapshot(), session.getVictimSnapshot());
        var voices = voices(session);
        var lines = selectedLines(session).stream()
                .map(selected -> {
                    var message = selected.message();
                    return new FinalCutSnapshot.FinalCutLine(
                        "line-" + message.getId(),
                        message.getSpeakerRole().name(),
                        displayName(message, names),
                        message.getContent().strip(),
                        avatarRef(session, message.getSpeakerRole()),
                        message.getSpeakerRole() == SpeakerRole.SCAMMER ? voices.scammer() : voices.victim(),
                        1.0, selected.roundNo());
                })
                .toList();
        if (lines.isEmpty()) throw new VideoException("NO_FINAL_LINES");
        return new FinalCutSnapshot(FinalCutSnapshot.SCHEMA, "WATCH", mode(), session.getId().toString(), kind.name(),
                names.scenario() == null || names.scenario().isBlank() ? "反诈情景演练" : names.scenario(),
                FinalCutSnapshot.LABEL, true, lines);
    }

    @Override
    public FinalCutDraft materialize(FinalCutSnapshot snapshot) {
        return materialize(snapshot, () -> true);
    }

    @Override
    public FinalCutDraft materialize(FinalCutSnapshot snapshot, BooleanSupplier leaseValid) {
        long audioDeadline = System.nanoTime() + AUDIO_BUDGET.toNanos();
        Duration timeout = Duration.ofMillis(properties.getTts().getCallTimeoutMs());
        List<FinalCutAudio> audio = new ArrayList<>();
        Map<String, byte[]> avatarImages = new LinkedHashMap<>();
        for (var line : snapshot.lines()) {
            if (!leaseValid.getAsBoolean()) throw new VideoException("LEASE_LOST");
            var segments = SentenceSegmenter.split(line.text());
            if (segments.isEmpty()) throw new VideoException("EMPTY_LINE");
            TtsClient.SynthesizedAudio synthesized;
            try {
                synthesized = tts.synthesizeForVideo(line.voiceId(), line.speed(), segments,
                        timeout, audioDeadline, leaseValid);
            } catch (TtsClient.TtsException ex) {
                log.warn("WATCH video audio failed round={} line={} {}", line.roundNo(), audio.size() + 1,
                        ex instanceof TtsClient.VideoTtsException ? ex.getMessage() : "category=tts_failed");
                throw new VideoException("TTS_FAILED", ex);
            }
            long duration = Math.max(1, Mp3Frames.durationMillis(synthesized.mp3()));
            audio.add(new FinalCutAudio(line.lineId(), synthesized.mp3(), duration));
            String ref = line.avatarRef();
            if (ref != null && !ref.isBlank() && !avatarImages.containsKey(ref)) {
                try {
                    avatarImages.put(ref, avatars.load(ref).bytes());
                } catch (RuntimeException ignored) {
                    // Avatars are decoration only; a missing or disabled image must not block a render.
                }
            }
        }
        return new FinalCutDraft(snapshot, audio, avatarImages);
    }

    @Override
    public boolean verify(FinalCutSnapshot snapshot) {
        if (!"WATCH".equals(snapshot.sourceModule()) || !FinalCutSnapshot.LABEL.equals(snapshot.label())
                || !snapshot.aiSimulated() || snapshot.lines().isEmpty()) return false;
        Optional<SimulationSession> found = sessions.findById(Long.parseLong(snapshot.sessionId()));
        if (found.isEmpty()) return false;
        SimulationSession session = found.get();
        VideoKind expected = session.getStatus() == SimulationStatus.FINISHED ? VideoKind.FULL : VideoKind.PARTIAL;
        if (session.getStatus() != SimulationStatus.FINISHED && session.getStatus() != SimulationStatus.INTERRUPTED) return false;
        if (!expected.name().equals(snapshot.kind())) return false;
        var expectedLines = selectedLines(session);
        if (expectedLines.size() != snapshot.lines().size()) return false;
        for (int i = 0; i < expectedLines.size(); i++) {
            var selected = expectedLines.get(i);
            var message = selected.message();
            var line = snapshot.lines().get(i);
            if (!message.getSpeakerRole().name().equals(line.speaker())
                    || !message.getContent().strip().equals(line.text())
                    || !("line-" + message.getId()).equals(line.lineId())
                    || (line.roundNo() != 0 && line.roundNo() != selected.roundNo())) return false;
        }
        return true;
    }

    /** Final lines: complete rounds only, real speaker messages only, in round/creation order. */
    @Override
    public FinalCutSnapshot forLayoutUpgrade(FinalCutSnapshot original) {
        if (!"FULL".equals(original.kind()) || !verify(original)) {
            throw new VideoException("SNAPSHOT_MISMATCH");
        }
        var session = sessions.findById(Long.parseLong(original.sessionId()))
                .orElseThrow(() -> new VideoException("VIDEO_MISSING"));
        var roundNumbers = new HashMap<String, Integer>();
        for (var selected : selectedLines(session)) {
            roundNumbers.put("line-" + selected.message().getId(), selected.roundNo());
        }
        var lines = original.lines().stream().map(line -> {
            Integer round = roundNumbers.get(line.lineId());
            if (round == null) throw new VideoException("SNAPSHOT_MISMATCH");
            return new FinalCutSnapshot.FinalCutLine(line.lineId(), line.speaker(), line.speakerName(),
                    line.text(), line.avatarRef(), line.voiceId(), line.speed(), round);
        }).toList();
        return new FinalCutSnapshot(original.schemaVersion(), original.sourceModule(), original.mode(),
                original.sessionId(), original.kind(), original.title(), original.label(), original.aiSimulated(), lines);
    }

    private record SelectedLine(SimulationMessage message, int roundNo) {}

    private List<SelectedLine> selectedLines(SimulationSession session) {
        var completeRounds = rounds.findBySessionIdOrderByRoundNoAsc(session.getId()).stream()
                .filter(round -> round.getPhase() == RoundPhase.COMPLETE)
                .toList();
        if (completeRounds.isEmpty()) return List.of();
        Map<Long, Integer> roundOrder = new HashMap<>();
        for (int i = 0; i < completeRounds.size(); i++) roundOrder.put(completeRounds.get(i).getId(), completeRounds.get(i).getRoundNo());
        var ids = completeRounds.stream().map(SimulationRound::getId).toList();
        var found = new ArrayList<>(messages.findByRoundIdIn(ids));
        found.sort(Comparator.comparingInt((SimulationMessage m) -> roundOrder.getOrDefault(m.getRoundId(), Integer.MAX_VALUE))
                .thenComparing(SimulationMessage::getCreatedAt)
                .thenComparing(SimulationMessage::getId));
        return found.stream()
                .filter(message -> message.getSpeakerRole() == SpeakerRole.SCAMMER || message.getSpeakerRole() == SpeakerRole.VICTIM)
                .filter(message -> message.getContent() != null && !message.getContent().isBlank())
                .map(message -> new SelectedLine(message, roundOrder.get(message.getRoundId())))
                .toList();
    }

    private String displayName(SimulationMessage message, ConfigurationSnapshots.Names names) {
        if (message.getSpeakerRole() == SpeakerRole.SCAMMER) {
            return names.scammer() == null || names.scammer().isBlank() ? "对方" : names.scammer();
        }
        return names.victim() == null || names.victim().isBlank() ? "当事人" : names.victim();
    }

    private String avatarRef(SimulationSession session, SpeakerRole role) {
        String json = role == SpeakerRole.SCAMMER ? session.getScammerSnapshot() : session.getVictimSnapshot();
        if (json == null || json.isBlank()) return null;
        try {
            JsonNode node = mapper.readTree(json);
            for (String field : new String[]{"speaking_avatar_key", "avatar_key"}) {
                String key = node.path(field).asText("");
                if (!key.isBlank() && key.startsWith("avatars/")) return key;
            }
        } catch (Exception ignored) {
            // A broken snapshot simply renders without an avatar; it is not part of the sanitized transcript.
        }
        return null;
    }

    private Voices voices(SimulationSession session) {
        String scammer = DEFAULT_SCAMMER_VOICE;
        String victim = DEFAULT_VICTIM_VOICE;
        if (session.getRuntimeSnapshot() != null) {
            try {
                JsonNode media = mapper.readTree(session.getRuntimeSnapshot()).path("media_config");
                String s = media.path("scammer_voice").asText("");
                String v = media.path("victim_voice").asText("");
                if (!s.isBlank()) scammer = s;
                if (!v.isBlank()) victim = v;
            } catch (Exception ignored) {
                // Fall back to configured voices; the isolated smoke run uses the silent provider anyway.
            }
        }
        return new Voices(scammer, victim);
    }

    private record Voices(String scammer, String victim) {}
}
