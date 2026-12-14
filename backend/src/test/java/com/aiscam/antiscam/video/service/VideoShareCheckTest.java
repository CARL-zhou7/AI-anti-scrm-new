package com.aiscam.antiscam.video.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot.FinalCutLine;
import com.aiscam.antiscam.video.snapshot.FinalCutSnapshotProvider;
import java.util.List;
import org.junit.jupiter.api.Test;

class VideoShareCheckTest {
    private final VideoShareCheck check = new VideoShareCheck();
    private final FinalCutSnapshotProvider provider = mock(FinalCutSnapshotProvider.class);

    private static FinalCutSnapshot snapshot(String kind, String label, boolean ai, List<FinalCutLine> lines) {
        return new FinalCutSnapshot(FinalCutSnapshot.SCHEMA, "WATCH", "WATCH", "9", kind, "虚构演绎", label, ai, lines);
    }

    private static FinalCutLine line(String speaker, String text) {
        return new FinalCutLine("l1", speaker, "角色甲", text, "avatars/aa.png", "voice:1", 1.0);
    }

    @Test
    void passesCleanFullSnapshot() {
        when(provider.verify(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        VideoShareCheck.Outcome outcome = check.evaluate(
                snapshot("FULL", "AI 模拟", true, List.of(line("SCAMMER", "您好，这里是银行客服。"))), provider);
        assertThat(outcome.passed()).isTrue();
        assertThat(outcome.reason()).isEqualTo("PASSED");
    }

    @Test
    void rejectsPartialVideo() {
        VideoShareCheck.Outcome outcome = check.evaluate(
                snapshot("PARTIAL", "AI 模拟", true, List.of(line("SCAMMER", "您好。"))), provider);
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.reason()).isEqualTo("PARTIAL_NOT_SHAREABLE");
    }

    @Test
    void rejectsInternalMaterialLeakedIntoLines() {
        when(provider.verify(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        VideoShareCheck.Outcome outcome = check.evaluate(
                snapshot("FULL", "AI 模拟", true, List.of(line("SCAMMER", "internal_note: 该轮风险分 90"))), provider);
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.reason()).isEqualTo("INTERNAL_MATERIAL");
    }

    @Test
    void rejectsMissingLabel() {
        VideoShareCheck.Outcome outcome = check.evaluate(
                snapshot("FULL", "演绎视频", true, List.of(line("SCAMMER", "您好。"))), provider);
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.reason()).isEqualTo("LABEL_MISSING");
    }

    @Test
    void rejectsWhenProviderCannotVerifySnapshot() {
        when(provider.verify(org.mockito.ArgumentMatchers.any())).thenReturn(false);
        VideoShareCheck.Outcome outcome = check.evaluate(
                snapshot("FULL", "AI 模拟", true, List.of(line("SCAMMER", "您好。"))), provider);
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.reason()).isEqualTo("SNAPSHOT_MISMATCH");
    }
}
