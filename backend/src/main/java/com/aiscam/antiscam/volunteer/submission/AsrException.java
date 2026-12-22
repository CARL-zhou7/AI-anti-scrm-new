package com.aiscam.antiscam.volunteer.submission;

/** A provider-side ASR failure. Only retryable failures are retried by the executor. */
public class AsrException extends RuntimeException {
    private final String code;
    private final boolean retryable;

    AsrException(String code, String message, boolean retryable) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }
}
