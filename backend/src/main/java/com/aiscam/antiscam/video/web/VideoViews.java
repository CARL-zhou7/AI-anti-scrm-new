package com.aiscam.antiscam.video.web;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Wire shapes for the video/share endpoints. Field names and nullability follow docs/V4/04-接口文档.md. */
public final class VideoViews {
    private VideoViews() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Video(
            String videoId,
            String sessionId,
            String kind,
            String renderStatus,
            String shareCheck,
            String label,
            String mediaUrl,
            String failureReason,
            String layoutUpgradeStatus,
            Integer layoutVersion) {}

    public record Share(String shareId, String url) {}

    public record Pending(String videoId, String shareCheck) {}

    public record PublicVideo(String label, boolean aiSimulated, String mediaUrl, String shareId, String videoId) {}

    public record Ok(boolean applied) {}
}
