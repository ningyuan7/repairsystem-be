package com.gaofeng.repair.aftersales.domain;

public enum AfterSalesStatus {
    OPEN,
    REVIEWING,
    APPROVED,
    REJECTED,
    IN_PROGRESS,
    CLOSED;

    public boolean terminal() {
        return this == REJECTED || this == CLOSED;
    }
}
