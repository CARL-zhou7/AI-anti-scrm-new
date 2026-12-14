package com.aiscam.antiscam.video.domain;

/** Render lifecycle of a teaching video. Share checking starts only after SUCCEEDED. */
public enum RenderStatus { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }
