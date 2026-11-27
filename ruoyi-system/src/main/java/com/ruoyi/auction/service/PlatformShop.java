package com.ruoyi.auction.service;

import java.util.Map;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** Fixed server-owned shop identity, independent from every real member and merchant. */
public final class PlatformShop {
    public static final String ACCOUNT_PHONE = "platform:official";
    private PlatformShop() { }
    public static Map<String,Object> require(AuctionMapper mapper) {
        Map<String,Object> shop=mapper.selectPlatformShop();
        if(shop==null) throw new ServiceException("官方店铺尚未初始化，请联系技术人员");
        return shop;
    }
    public static Long merchantId(AuctionMapper mapper) { return ((Number)require(mapper).get("merchantId")).longValue(); }
}
