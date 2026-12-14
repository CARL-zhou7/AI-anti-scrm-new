package com.aiscam.antiscam.simulation.domain;

/**
 * Frozen at start: NONE preserves automatic sessions; ADMIN_TEST enables the review gate.
 * Historic private-test sessions retain their stored mode.
 */
public enum InterventionMode {
    NONE, ADMIN_TEST
}
