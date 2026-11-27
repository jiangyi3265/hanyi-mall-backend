package com.ruoyi.auction.live;

import java.util.Map;
import static com.ruoyi.auction.live.LiveRules.*;

/** Only the administrator can bind a room to the platform shop. Hosts cannot supply a merchant ID. */
final class LiveInventoryScope {
    final String condition;
    final long value;
    final boolean official;
    private LiveInventoryScope(String condition,long value,boolean official){this.condition=condition;this.value=value;this.official=official;}
    static String grant(String room) {
        return "EXISTS(SELECT 1 FROM live_room_consignment c WHERE c.room_id=" + room
                + " AND c.goods_id=g.goods_id AND c.merchant_id=g.merchant_id)";
    }
    String selectable(long room) {
        return official ? "(" + condition + " OR " + grant(Long.toString(room)) + ")" : condition;
    }
    String mounted(String alias) {
        String link = alias + ".market_link=1";
        if (official) link += " AND " + grant(alias + ".room_id");
        return "(" + condition + " OR (" + link + "))";
    }
    static LiveInventoryScope of(LiveStore db,Map<String,Object> room){
        Map<String,Object> binding=db.one("SELECT b.merchant_id,p.merchant_id platform_id FROM live_official_room b LEFT JOIN auc_platform_shop p ON p.shop_id=1 AND p.merchant_id=b.merchant_id WHERE b.room_id=?",room.get("id"));
        if(binding==null)return new LiveInventoryScope("m.user_id=?",id(room.get("storeOwnerUserId") == null ? room.get("host_user_id") : room.get("storeOwnerUserId")),false);
        require(binding.get("platform_id")!=null,"官方店铺绑定已变化，请联系管理员");
        return new LiveInventoryScope("m.merchant_id=?",id(binding.get("merchant_id")),true);
    }
}
