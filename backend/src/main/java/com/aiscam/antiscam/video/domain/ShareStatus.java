package com.aiscam.antiscam.video.domain;

/**
 * Share lifecycle. PENDING is created while the share check runs; ACTIVE is the only status that serves bytes.
 * REVOKED shares stay permanently invalid; a new share always uses a new nonce/token.
 */
public enum ShareStatus { PENDING, ACTIVE, REVOKED, REJECTED }
