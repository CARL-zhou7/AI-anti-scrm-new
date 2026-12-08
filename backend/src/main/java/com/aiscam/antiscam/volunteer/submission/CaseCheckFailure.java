package com.aiscam.antiscam.volunteer.submission;

class CaseCheckFailure extends RuntimeException {
    private final boolean retryable;
    private final String code;

    CaseCheckFailure(String code, String message, boolean retryable) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }

    String code() { return code; }
    boolean retryable() { return retryable; }
}
