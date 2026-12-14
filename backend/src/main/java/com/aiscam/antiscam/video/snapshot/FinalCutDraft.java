package com.aiscam.antiscam.video.snapshot;

import java.util.Map;

/** Everything the renderer needs: the sanitized snapshot, one real MP3 per line and optional avatar images. */
public record FinalCutDraft(FinalCutSnapshot snapshot, java.util.List<FinalCutAudio> audio, Map<String, byte[]> avatars) {}
