package com.aiscam.antiscam.video.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aiscam.antiscam.config.VideoProperties;
import com.aiscam.antiscam.media.Mp3Frames;
import com.aiscam.antiscam.media.SentenceSegmenter;
import com.aiscam.antiscam.media.SilentTtsClient;
import com.aiscam.antiscam.video.snapshot.FinalCutAudio;
import com.aiscam.antiscam.video.snapshot.FinalCutDraft;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Renders a synthetic final cut with the real FFmpeg binary. This is the same code path the worker uses, so a broken
 * slide, concat list or MP3 merge shows up here instead of only inside the end-to-end smoke run.
 */
class VideoRendererTest {
    private static final String FFMPEG = System.getenv("VIDEO_FFMPEG");

    @TempDir
    Path work;

    @Test
    void rendersH264AacMp4FromRealMp3Lines() throws Exception {
        Assumptions.assumeTrue(FFMPEG != null && !FFMPEG.isBlank(), "VIDEO_FFMPEG is not set");

        VideoProperties properties = new VideoProperties();
        // New renders default to a native 1080p source frame; no 720p artifact is upscaled to pretend to be HD.
        assertEquals(1920, properties.getWidth());
        assertEquals(1080, properties.getHeight());
        properties.setFfmpegPath(FFMPEG);
        properties.setFfmpegTimeoutSeconds(180);
        VideoRenderer renderer = new VideoRenderer(properties);

        SilentTtsClient tts = new SilentTtsClient();
        List<FinalCutSnapshot.FinalCutLine> lines = new ArrayList<>();
        List<FinalCutAudio> audio = new ArrayList<>();
        List<String> texts = List.of("这是第一句定稿台词，用于验证字幕和音频。", "这是第二句定稿台词。");
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            String lineId = "L" + (i + 1);
            var synthesized = tts.synthesize("synthetic", 1.0, SentenceSegmenter.split(text), Duration.ofSeconds(5));
            lines.add(new FinalCutSnapshot.FinalCutLine(lineId, i == 0 ? "SCAMMER" : "VICTIM",
                    i == 0 ? "林某" : "陈某", text, null, "synthetic-voice", 1.0, 1));
            audio.add(new FinalCutAudio(lineId, synthesized.mp3(), Mp3Frames.durationMillis(synthesized.mp3())));
        }
        var snapshot = new FinalCutSnapshot(FinalCutSnapshot.SCHEMA, "WATCH", "WATCH", "42", "FULL",
                "虚构案例演练", FinalCutSnapshot.LABEL, true, lines);
        var draft = new FinalCutDraft(snapshot, audio, Map.of());

        var rendered = renderer.render(draft, work.resolve("render"));

        assertTrue(Files.isRegularFile(rendered.mp4()), "mp4 must exist");
        assertTrue(Files.size(rendered.mp4()) > 1024, "mp4 must contain real media");
        assertTrue(Files.size(rendered.srt()) > 0, "srt must exist");
        String probe = probe(rendered.mp4());
        assertTrue(probe.contains("Video: h264"), "video stream must be h264: " + probe);
        assertTrue(probe.contains("Audio: aac"), "audio stream must be aac: " + probe);
        assertTrue(probe.contains("1920x1080"), "source frames must render natively at 1920x1080: " + probe);
        assertEquals(true, Files.size(rendered.cover()) > 0);
    }

    @Test
    void keepsTheLeftMessageUntilTheRightReplyAndClearsAtTheNextRound() throws Exception {
        var left = new FinalCutSnapshot.FinalCutLine("L", "SCAMMER", "Left", "same text", null, "v1", 1, 1);
        var right = new FinalCutSnapshot.FinalCutLine("R", "VICTIM", "Right", "same text", null, "v2", 1, 1);
        var roundTwo = new FinalCutSnapshot.FinalCutLine("L2", "SCAMMER", "Left", "same text", null, "v1", 1, 2);
        var participants = Map.of("SCAMMER", left, "VICTIM", right);
        var first = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(
                SlideRenderer.png(left, Map.of("SCAMMER", left), Map.of(), "test", false, 1280, 720)));
        var second = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(
                SlideRenderer.png(right, participants, Map.of(), "test", false, 1280, 720)));
        var nextRound = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(
                SlideRenderer.png(roundTwo, Map.of("SCAMMER", roundTwo), Map.of(), "test", false, 1280, 720)));
        assertEquals(0xff1e293b, first.getRGB(290, 610));     // left message appears first
        assertEquals(0xff0f172a, first.getRGB(970, 610));     // no right reply yet
        assertEquals(0xff1e293b, second.getRGB(290, 610));    // left message remains
        // Both avatar rings are the same size and vertically aligned.
        assertEquals(0xff94a3b8, second.getRGB(336, 154));
        assertEquals(0xff60a5fa, second.getRGB(944, 154));
        assertEquals(0xff94a3b8, second.getRGB(336, 286));
        assertEquals(0xff60a5fa, second.getRGB(944, 286));
        assertEquals(0xff1e293b, second.getRGB(970, 610));    // right reply appears
        assertEquals(0xff0f172a, nextRound.getRGB(970, 610)); // new round removes prior reply
        assertTrue(!java.util.Arrays.equals(first.getRGB(575, 91, 130, 30, null, 0, 130),
                nextRound.getRGB(575, 91, 130, 30, null, 0, 130)), "round indicator changes");
    }

    @Test
    void displaysLongDialogueWithoutTruncatingTheLastSentence() {
        String text = "\u6d4b\u8bd5\u53f0\u8bcd ".repeat(68) + "\u7ed3\u675f";
        var image = new java.awt.image.BufferedImage(1280, 720, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            var visibleRows = SlideRenderer.fitDialogue(graphics, text, 492, 251);
            assertEquals(text, String.join("", visibleRows));
        } finally {
            graphics.dispose();
        }
    }

    private String probe(Path media) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(FFMPEG, "-hide_banner", "-i", media.toString());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return output;
    }
}
