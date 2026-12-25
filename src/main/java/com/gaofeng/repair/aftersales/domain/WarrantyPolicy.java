package com.gaofeng.repair.aftersales.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class WarrantyPolicy {
    private Long id;
    private String categoryCode;
    private int partsDays;
    private int laborDays;
    private Instant effectiveFrom;
}
