package com.aiscam.antiscam.volunteer.submission;

/** ASR is not configured or is not authorized; retrying cannot help until an operator fixes the provider. */
public class TranscriptionUnavailableException extends RuntimeException {
    private final String code;

    TranscriptionUnavailableException(String code, String message) {
        super(message);
        this.code = code;
    }

    String code() {
        return code;
    }
}
