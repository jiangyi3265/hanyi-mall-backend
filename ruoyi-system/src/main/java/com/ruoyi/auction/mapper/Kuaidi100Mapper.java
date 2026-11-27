package com.ruoyi.auction.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** Persistence for the courier tracking integration. */
@Mapper
public interface Kuaidi100Mapper
{
    int claimQuery(@Param("shipmentId") Long shipmentId);
    Map<String, Object> selectShipment(@Param("orderId") Long orderId);

    Map<String, Object> selectShipmentById(@Param("shipmentId") Long shipmentId);

    Map<String, Object> selectShipmentByTracking(@Param("carrierCode") String carrierCode,
            @Param("trackingNo") String trackingNo);

    List<Map<String, Object>> selectDueShipments(@Param("limit") int limit);

    int updateSubscription(Map<String, Object> values);

    int updateTrace(Map<String, Object> values);
}
