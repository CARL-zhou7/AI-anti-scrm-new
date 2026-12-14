package com.aiscam.antiscam.video.render;

import java.nio.file.Path;

/** Files produced by one render attempt inside the work directory. */
public record RenderedVideo(Path mp4, Path srt, Path cover, long durationMs) {}
