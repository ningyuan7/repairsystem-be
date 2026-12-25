package com.gaofeng.repair.aftersales.mapper;

import com.gaofeng.repair.aftersales.domain.*;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface AfterSalesMapper {
    AfterSalesOrder order(long id);
    AfterSalesOrder lockOrder(long id);
    List<AfterSalesOrder> list(@Param("status") String status, @Param("ticketId") Long ticketId);
    void insertOrder(AfterSalesOrder order);
    int updateOrder(AfterSalesOrder order);

    List<AfterSalesItem> items(long orderId);
    void insertItem(AfterSalesItem item);
    int markItemsClosed(long orderId);

    WarrantyPolicy latestPolicy(String categoryCode);

    List<CostReversal> costReversalsByOrder(long afterSalesOrderId);
    List<CostReversal> costReversalsByTicket(long ticketId);
    void insertCostReversal(CostReversal reversal);

    List<AssetReversal> assetReversalsByOrder(long afterSalesOrderId);
    void insertAssetReversal(AssetReversal reversal);

    void insertOutboxEvent(OutboxEvent event);
    List<OutboxEvent> pendingOutboxEvents(@Param("limit") int limit);
    int markOutboxProcessed(String id);

    List<Long> findInconsistentReturnAssets();
    List<Long> findClosedReturnsWithoutCostReversal();
}
