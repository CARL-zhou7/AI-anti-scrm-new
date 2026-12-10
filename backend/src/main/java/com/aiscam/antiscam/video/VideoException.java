package com.aiscam.antiscam.video;

/** Failure raised while building or rendering a final cut; the code is persisted as the failure reason. */
public class VideoException extends RuntimeException {
    private final String code;

    public VideoException(String code) {
        super(code);
        this.code = code;
    }

    public VideoException(String code, Throwable cause) {
        super(code, cause);
        this.code = code;
    }

    public String code() { return code; }
}
