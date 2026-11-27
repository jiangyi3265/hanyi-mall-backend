package com.ruoyi.auction.service;

import java.util.Map;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** Display removal never deletes stock, order, bid or settlement history. */
public final class StorefrontVisibility {
    private StorefrontVisibility() { }
    public static boolean hidden(Map<String,Object> row) {
        Object value=row==null ? null : row.get("storefrontHidden");
        if (value instanceof Boolean) return (Boolean) value;
        return value instanceof Number ? ((Number)value).intValue()!=0 : "1".equals(String.valueOf(value));
    }
    public static void change(AuctionMapper mapper,Long goodsId,Long merchantId,boolean hidden) {
        Map<String,Object> goods=mapper.lockGoodsById(goodsId);
        if(goods==null || (merchantId!=null && !merchantId.equals(((Number)goods.get("merchantId")).longValue())))
            throw new ServiceException("作品不存在或无权操作");
        if(mapper.lockActiveAuctionForGoods(goodsId)!=null)
            throw new ServiceException("本作品还有未结束的拍卖，请结束或取消场次后再删除展示");
        if(mapper.updateStorefrontVisibility(goodsId,hidden?1:0)!=1)
            throw new ServiceException("展示状态已变化，请刷新重试");
    }
}
