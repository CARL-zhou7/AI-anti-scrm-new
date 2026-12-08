package com.aiscam.antiscam.volunteer.submission;

import java.nio.file.Path;

/** Adapter port for speech recognition. No production adapter is verified in this iteration. */
interface TranscriptionClient {
    String transcribe(Path audio, String mimeType);
}
