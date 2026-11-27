package com.ruoyi.auction.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

public interface ShouqianbaMapper {
    int storageTables();
    Map<String,Object> find(@Param("paymentNo") String paymentNo);
    Map<String,Object> lock(@Param("paymentNo") String paymentNo);
    Map<String,Object> active(@Param("orderId") Long orderId);
    Map<String,Object> risk(@Param("orderId") Long orderId);
    int insert(Map<String,Object> payment);
    int update(Map<String,Object> payment);
    List<Map<String,Object>> list(Map<String,Object> query);
    List<Map<String,Object>> due(@Param("environment") String environment);
}
