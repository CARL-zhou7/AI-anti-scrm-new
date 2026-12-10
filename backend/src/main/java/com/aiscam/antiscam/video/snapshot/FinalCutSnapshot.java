package com.aiscam.antiscam.video.snapshot;

import java.util.List;

/**
 * Immutable, module-neutral final-cut snapshot. Any module (WATCH now, REVERSE later) renders exactly these lines; the
 * video layer never reads session tables. The snapshot must never carry internal notes, prompts, scores or funds.
 */
public record FinalCutSnapshot(
        String schemaVersion,
        String sourceModule,
        String mode,
        String sessionId,
        String kind,
        String title,
        String label,
        boolean aiSimulated,
        List<FinalCutLine> lines) {

    public static final String SCHEMA = "final-cut-v1";
    public static final String LABEL = "AI 模拟";

    public FinalCutSnapshot {
        lines = List.copyOf(lines);
    }

    public record FinalCutLine(
            String lineId,
            String speaker,
            String speakerName,
            String text,
            String avatarRef,
            String voiceId,
            double speed,
            int roundNo) {
        public FinalCutLine(String lineId, String speaker, String speakerName, String text, String avatarRef,
                String voiceId, double speed) {
            this(lineId, speaker, speakerName, text, avatarRef, voiceId, speed, 0);
        }
    }
}
