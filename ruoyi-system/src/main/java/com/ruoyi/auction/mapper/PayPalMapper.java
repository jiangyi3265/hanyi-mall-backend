package com.ruoyi.auction.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

public interface PayPalMapper {
    int storageTables();
    Map<String,Object> find(@Param("paymentNo") String paymentNo);
    Map<String,Object> lock(@Param("paymentNo") String paymentNo);
    Map<String,Object> active(@Param("orderId") Long orderId);
    Map<String,Object> risk(@Param("orderId") Long orderId);
    String riskEvent(Map<String,Object> payment);
    Map<String,Object> byProvider(@Param("environment") String environment, @Param("providerOrderId") String providerOrderId,
                                @Param("captureId") String captureId, @Param("paymentNo") String paymentNo);
    int insert(Map<String,Object> payment);
    int update(Map<String,Object> payment);
    List<Map<String,Object>> list(Map<String,Object> query);
    List<Map<String,Object>> due(@Param("environment") String environment);
    int refundLegacyPayment(@Param("paymentNo") String paymentNo);
    int insertEvent(Map<String,Object> event);
    List<Map<String,Object>> pendingEvents(@Param("environment") String environment);
    int updateEvent(Map<String,Object> event);
}
