package com.gaofeng.repair.logistics.mapper;

import com.gaofeng.repair.logistics.domain.*;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

public interface LogisticsMapper {
    Shipment shipment(long id);
    Shipment lockShipment(long id);
    List<Shipment> shipmentsForPurchaseOrder(long purchaseOrderId);
    List<Shipment> staleNonTerminalShipments(@Param("watermark") Instant watermark);
    void insertShipment(Shipment shipment);
    int updateShipment(Shipment shipment);

    List<ShipmentParcel> parcels(long shipmentId);
    ShipmentParcel parcelBySeq(@Param("shipmentId") long shipmentId, @Param("seq") int seq);
    void insertParcel(ShipmentParcel parcel);
    int updateParcel(ShipmentParcel parcel);

    List<ShipmentEvent> events(long shipmentId);
    int insertEventIgnore(ShipmentEvent event);

    String lookupNormalizedStatus(@Param("carrierCode") String carrierCode, @Param("rawStatus") String rawStatus);

    ShipmentOverride activeOverride(long shipmentId);
    List<ShipmentOverride> overrides(long shipmentId);
    void insertOverride(ShipmentOverride override);
    int revokeOverride(@Param("id") long id, @Param("shipmentId") long shipmentId);

    List<ShipmentAlert> alerts(long shipmentId);
    int countOpenAlert(@Param("shipmentId") long shipmentId, @Param("alertType") String alertType);
    void insertAlert(ShipmentAlert alert);

    ArrivalDraft arrivalDraft(long id);
    ArrivalDraft arrivalDraftByShipment(long shipmentId);
    List<ArrivalDraft> listArrivalDrafts(@Param("status") String status);
    void insertArrivalDraft(ArrivalDraft draft);
    int markArrivalDraftConfirmed(@Param("id") long id, @Param("receiptId") long receiptId, @Param("confirmedBy") long confirmedBy);
}
