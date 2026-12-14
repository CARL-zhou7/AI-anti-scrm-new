package com.aiscam.antiscam.video.render;

/** Subtitle writer: prints the sanitized final lines without speaker names or internal metadata. */
final class SubtitleWriter {
    private SubtitleWriter() {}

    static String srt(VideoTimeline timeline) {
        StringBuilder out = new StringBuilder();
        int index = 1;
        for (VideoTimeline.Cue cue : timeline.cues()) {
            out.append(index++).append('\n')
                    .append(stamp(cue.startMs())).append(" --> ").append(stamp(cue.endMs())).append('\n')
                    .append(cue.line().text().replace("\r\n", "\n").replace('\r', '\n')).append("\n\n");
        }
        return out.toString();
    }

    private static String stamp(long millis) {
        long ms = Math.max(0, millis);
        long hours = ms / 3_600_000;
        long minutes = (ms % 3_600_000) / 60_000;
        long seconds = (ms % 60_000) / 1000;
        long remainder = ms % 1000;
        return String.format("%02d:%02d:%02d,%03d", hours, minutes, seconds, remainder);
    }
}
