package com.aiscam.antiscam.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Binds {@code app.video.*}: private final-cut store, ffmpeg location and the render/share worker. */
@ConfigurationProperties("app.video")
public class VideoProperties {
    private String storeDir = "var/video-store";
    private String workDir = "var/video-work";
    private String ffmpegPath = "";
    private boolean workerEnabled = true;
    private long pollMs = 2_000;
    private long initialDelayMs = 3_000;
    private int batch = 5;
    private int renderMaxAttempts = 2;
    private long leaseSeconds = 180;
    private long ffmpegTimeoutSeconds = 600;
    // Render the source frames at 1080p by default: the slide renderer draws at this size and FFmpeg never upscales
    // an older 720p artifact. Existing videos keep their stored object; only new renders use these defaults.
    private int width = 1920;
    private int height = 1080;
    private int fps = 25;
    /** Optional HMAC key for share tokens. Blank means an ephemeral per-JVM key (replays survive restarts only in isolated runs). */
    private String shareSecret = "";

    public String getStoreDir() { return storeDir; }
    public void setStoreDir(String value) { storeDir = value; }

    public String getWorkDir() { return workDir; }
    public void setWorkDir(String value) { workDir = value; }

    public String getFfmpegPath() { return ffmpegPath; }
    public void setFfmpegPath(String value) { ffmpegPath = value == null ? "" : value; }

    public boolean isWorkerEnabled() { return workerEnabled; }
    public void setWorkerEnabled(boolean value) { workerEnabled = value; }

    public long getPollMs() { return pollMs; }
    public void setPollMs(long value) { pollMs = positive("poll-ms", value); }

    public long getInitialDelayMs() { return initialDelayMs; }
    public void setInitialDelayMs(long value) { initialDelayMs = positive("initial-delay-ms", value); }

    public int getBatch() { return batch; }
    public void setBatch(int value) { batch = positive("batch", value); }

    public int getRenderMaxAttempts() { return renderMaxAttempts; }
    public void setRenderMaxAttempts(int value) { renderMaxAttempts = positive("render-max-attempts", value); }

    public long getLeaseSeconds() { return leaseSeconds; }
    public void setLeaseSeconds(long value) { leaseSeconds = positive("lease-seconds", value); }

    public long getFfmpegTimeoutSeconds() { return ffmpegTimeoutSeconds; }
    public void setFfmpegTimeoutSeconds(long value) { ffmpegTimeoutSeconds = positive("ffmpeg-timeout-seconds", value); }

    public int getWidth() { return width; }
    public void setWidth(int value) { width = positive("width", value); }

    public int getHeight() { return height; }
    public void setHeight(int value) { height = positive("height", value); }

    public int getFps() { return fps; }
    public void setFps(int value) { fps = positive("fps", value); }

    public String getShareSecret() { return shareSecret; }
    public void setShareSecret(String value) { shareSecret = value == null ? "" : value; }

    private static long positive(String name, long value) {
        if (value <= 0) throw new IllegalArgumentException("app.video." + name + " must be positive");
        return value;
    }

    private static int positive(String name, int value) {
        if (value <= 0) throw new IllegalArgumentException("app.video." + name + " must be positive");
        return value;
    }
}
