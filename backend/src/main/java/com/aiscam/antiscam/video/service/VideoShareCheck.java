package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshotProvider;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * Deterministic share gate for a rendered final cut. It never asks a human or a model: it re-verifies the stored
 * snapshot against the module's finalized data and rejects anything that could leak internal material or mark an
 * incomplete rehearsal as shareable. A new render revision must be checked again before its link is activated.
 */
@Service
public class VideoShareCheck {
    public record Outcome(boolean passed, String reason) {}

    private static final List<String> INTERNAL_MARKERS = List.of(
            "internal_note", "internalnote", "risk_score", "trust_score", "prompt", "system:", "assistant:",
            "evidencejson", "【内部】", "内部备注", "内部独白");

    public Outcome evaluate(FinalCutSnapshot snapshot, FinalCutSnapshotProvider provider) {
        if (snapshot == null) return new Outcome(false, "SNAPSHOT_MISSING");
        if (!FinalCutSnapshot.SCHEMA.equals(snapshot.schemaVersion())) return new Outcome(false, "SNAPSHOT_SCHEMA");
        if (!"FULL".equals(snapshot.kind())) return new Outcome(false, "PARTIAL_NOT_SHAREABLE");
        if (snapshot.lines() == null || snapshot.lines().isEmpty()) return new Outcome(false, "NO_FINAL_LINES");
        if (!FinalCutSnapshot.LABEL.equals(snapshot.label()) || !snapshot.aiSimulated()) {
            return new Outcome(false, "LABEL_MISSING");
        }
        if (provider == null || !provider.verify(snapshot)) return new Outcome(false, "SNAPSHOT_MISMATCH");
        for (FinalCutSnapshot.FinalCutLine line : snapshot.lines()) {
            if (line.text() == null || line.text().isBlank()) return new Outcome(false, "EMPTY_LINE");
            if (!"SCAMMER".equals(line.speaker()) && !"VICTIM".equals(line.speaker())) {
                return new Outcome(false, "SPEAKER_INVALID");
            }
            String text = line.text().toLowerCase(Locale.ROOT);
            for (String marker : INTERNAL_MARKERS) {
                if (text.contains(marker)) return new Outcome(false, "INTERNAL_MATERIAL");
            }
            if (line.text().codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n')) {
                return new Outcome(false, "CONTROL_CHARACTER");
            }
        }
        return new Outcome(true, "PASSED");
    }
}
