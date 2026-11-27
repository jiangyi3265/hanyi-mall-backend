package com.ruoyi.auction.service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** A video only exposes goods which are still visible through the public storefront. */
public final class VideoGoodsLinks {
    private VideoGoodsLinks() { }

    public static Long id(Object value) {
        if (value == null || "".equals(String.valueOf(value).trim())) return null;
        String text = String.valueOf(value).trim();
        if (!text.matches("[1-9][0-9]{0,18}")) throw new ServiceException("请选择有效的关联商品");
        try { return Long.valueOf(text); }
        catch (NumberFormatException error) { throw new ServiceException("请选择有效的关联商品"); }
    }

    public static List<Map<String,Object>> choices(AuctionMapper mapper, String keyword) {
        Map<String,Object> query = new HashMap<>();
        query.put("publicOnly", true); query.put("limit", 50); query.put("keyword", keyword);
        return mapper.selectGoods(query);
    }

    public static Map<String,Object> find(AuctionMapper mapper, Object value) {
        Long goodsId = id(value);
        if (goodsId == null) return null;
        Map<String,Object> query = new HashMap<>();
        query.put("publicOnly", true); query.put("limit", 1); query.put("goodsId", goodsId);
        List<Map<String,Object>> rows = mapper.selectGoods(query);
        if (rows.isEmpty()) return null;
        Map<String,Object> goods = rows.get(0), result = new LinkedHashMap<>();
        for (String key : new String[]{"goodsId","title","image","price","merchantName","displayStatus","auctionId","itemRoute"})
            if (goods.get(key) != null) result.put(key, goods.get(key));
        result.put("linkLabel", goods.get("auctionId") == null ? "查看商品" : "查看拍卖");
        return result;
    }

    public static Map<String,Object> normalize(AuctionMapper mapper, Map<String,Object> body, Map<String,Object> current) {
        Map<String,Object> result = new HashMap<>(body);
        Object type = body.containsKey("contentType") ? body.get("contentType") : current.get("contentType");
        if (!"video".equals(type)) {
            result.put("relatedGoodsId", null);
            return result;
        }
        if (!body.containsKey("relatedGoodsId")) return result;
        Long selected = id(body.get("relatedGoodsId"));
        // Unrelated edits can preserve a previously linked, now hidden product.
        boolean unchanged = "video".equals(current.get("contentType")) && Objects.equals(selected, id(current.get("relatedGoodsId")));
        if (selected != null && !unchanged && find(mapper, selected) == null)
            throw new ServiceException("关联商品不存在或尚未通过审核，请重新选择");
        result.put("relatedGoodsId", selected);
        return result;
    }

    public static void attach(AuctionMapper mapper, Map<String,Object> content) {
        if (content == null || !"video".equals(content.get("contentType"))) return;
        Map<String,Object> goods = find(mapper, content.remove("relatedGoodsId"));
        if (goods != null) content.put("relatedGoods", goods);
    }
}
