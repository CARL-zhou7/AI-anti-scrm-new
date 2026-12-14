package com.aiscam.antiscam.video.render;

import com.aiscam.antiscam.video.snapshot.FinalCutAudio;
import com.aiscam.antiscam.video.snapshot.FinalCutDraft;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot;
import com.aiscam.antiscam.video.VideoException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Pure timeline math: one subtitle cue per line, using the actual decoded MP3 duration of that line. */
public record VideoTimeline(long totalMs, List<Cue> cues) {
    public record Cue(int index, FinalCutSnapshot.FinalCutLine line, long startMs, long endMs) {}

    public static VideoTimeline of(FinalCutDraft draft, long gapMs, long tailMs) {
        Map<String, Long> durations = new HashMap<>();
        for (FinalCutAudio audio : draft.audio()) {
            if (audio.durationMs() <= 0 || audio.mp3() == null || audio.mp3().length == 0) {
                throw new VideoException("AUDIO_INVALID");
            }
            durations.put(audio.lineId(), audio.durationMs());
        }
        List<Cue> cues = new ArrayList<>();
        long cursor = 0;
        List<FinalCutSnapshot.FinalCutLine> lines = draft.snapshot().lines();
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            Long duration = durations.get(line.lineId());
            if (duration == null) throw new VideoException("AUDIO_MISSING");
            long start = cursor;
            long end = start + duration;
            cues.add(new Cue(i, line, start, end));
            cursor = end + (i < lines.size() - 1 ? gapMs : 0);
        }
        if (cues.isEmpty()) throw new VideoException("NO_FINAL_LINES");
        long lastEnd = cues.get(cues.size() - 1).endMs();
        return new VideoTimeline(lastEnd + tailMs, List.copyOf(cues));
    }
}
