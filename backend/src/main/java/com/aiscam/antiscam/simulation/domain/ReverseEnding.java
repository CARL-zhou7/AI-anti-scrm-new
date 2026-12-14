package com.aiscam.antiscam.simulation.domain;

public enum ReverseEnding {
    CONTINUE, PRE_CLOSE, PROGRESS, END;

    public static final int MAX_ROUNDS = 25;

    public static ReverseEnding settle(int round, boolean preparing, boolean explicitlyEnded, boolean requestedPreClose) {
        if (round == MAX_ROUNDS || explicitlyEnded) return END;
        if (round < 10) return CONTINUE;
        if (round >= 21) return PRE_CLOSE;
        if (preparing || requestedPreClose) return PRE_CLOSE;
        return CONTINUE;
    }
}
