package com.aiscam.antiscam.simulation.domain;

public enum ReverseEnding {
    CONTINUE, PRE_CLOSE, PROGRESS, END;

    public static final int MAX_ROUNDS = 25;

    public static ReverseEnding settle(int round, ReverseEnding requested) {
        if (round >= MAX_ROUNDS || requested == END) return END;
        if (round < 10) return CONTINUE;
        if (round >= 21 || requested == PRE_CLOSE) return PRE_CLOSE;
        return CONTINUE;
    }
}
