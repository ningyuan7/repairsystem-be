package com.gaofeng.repair.logistics.simulator;

import com.gaofeng.repair.logistics.domain.CarrierCode;
import com.gaofeng.repair.logistics.domain.NormalizedState;

import java.time.Instant;
import java.util.List;

/**
 * 承运商适配器接口（v1 由模拟器实现，后续接真实承运商只需替换实现类）。
 */
public interface CarrierAdapter {

    record RawEvent(
            int parcelSeq,
            String rawStatus,
            Instant eventTime,
            String location,
            String receivedBy
    ) {}

    CarrierCode code();

    List<RawEvent> pullEvents(String waybillNo, Instant since);

    NormalizedState normalize(String rawStatus);
}
