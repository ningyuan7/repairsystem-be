package com.gaofeng.repair.logistics.domain;

public enum NormalizedState {
    CREATED(1, false),
    PICKED_UP(2, false),
    IN_TRANSIT(3, false),
    OUT_FOR_DELIVERY(4, false),
    DELIVERED(5, true),
    EXCEPTION(3, false),
    RETURNED(6, true),
    UNKNOWN(0, false);

    private final int rank;
    private final boolean terminal;

    NormalizedState(int rank, boolean terminal) {
        this.rank = rank;
        this.terminal = terminal;
    }

    public int rank() {
        return rank;
    }

    public boolean terminal() {
        return terminal;
    }

    public boolean isProgressState() {
        return this == CREATED || this == PICKED_UP || this == IN_TRANSIT || this == OUT_FOR_DELIVERY || this == DELIVERED;
    }
}
