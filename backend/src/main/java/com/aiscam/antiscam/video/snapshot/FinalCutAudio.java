package com.aiscam.antiscam.video.snapshot;

/** Audio material for one snapshot line: real decoded MP3 bytes plus the actual playing time. */
public record FinalCutAudio(String lineId, byte[] mp3, long durationMs) {}
