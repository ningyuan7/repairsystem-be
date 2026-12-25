package com.gaofeng.repair.aftersales.domain;

import lombok.Data;

@Data
public class AfterSalesItem {
    private Long id;
    private Long orderId;
    private Long purchaseItemId;
    private Long assetId;
    private int qty;
    private String disposition;
}
