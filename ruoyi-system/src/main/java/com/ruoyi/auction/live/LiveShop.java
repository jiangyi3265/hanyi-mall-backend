package com.ruoyi.auction.live;

import java.util.*;
import java.math.BigDecimal;
import com.ruoyi.auction.service.BusinessFees;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.auction.mapper.AuctionMapper;
import static com.ruoyi.auction.live.LiveRules.*;

/** Live room placement only. Pricing, SKU inventory, shipping and settlement stay in the shop. */
@Service
public class LiveShop {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired AuctionAppService app;
    @Autowired AuctionMapper orders;
    static final String SALE = "g.goods_type<>'auction' AND g.status='on_sale' AND g.audit_status='approved' AND g.storefront_hidden=0 AND g.stock>0 AND m.status='approved'";
    static final String FIELDS = "g.goods_id,g.title,g.cover_image,g.price,g.stock,g.has_skus,m.name store_name";
    static final String JOIN = " FROM auc_goods g JOIN auc_merchant m ON m.merchant_id=g.merchant_id";

    private Map<String,Object> supplier(long gid,long uid,boolean lock) {
        Map<String,Object> item=db.one("SELECT g.merchant_id,g.goods_type"+JOIN+
                " WHERE g.goods_id=? AND m.user_id=? AND m.status='approved'"+(lock?" FOR UPDATE":""),gid,uid);
        require(item!=null,"仅供货店家可管理这件商品的代卖授权");
        return item;
    }

    public List<Map<String,Object>> myShowcases(String token) {
        long uid=live.user(token);
        require(approvedSeller(db,uid),"请先完成开店入驻");
        return db.list("SELECT r.id,r.title FROM live_room r WHERE r.host_user_id=? AND r.status<>'cancelled'"+
                " AND NOT EXISTS(SELECT 1 FROM live_official_room b WHERE b.room_id=r.id)"+
                " AND NOT EXISTS(SELECT 1 FROM live_room_store_owner s WHERE s.room_id=r.id AND s.owner_user_id<>r.host_user_id) ORDER BY r.id DESC",uid);
    }

    public List<Map<String,Object>> consignmentRooms(long gid,String token) {
        Map<String,Object> item=supplier(gid,live.user(token),false);
        return db.list("SELECT r.id,r.title,r.title_en,(c.goods_id IS NOT NULL) granted FROM live_room r"+
                " LEFT JOIN live_official_room o ON o.room_id=r.id LEFT JOIN auc_platform_shop p ON p.shop_id=1 AND p.merchant_id=o.merchant_id"+
                " LEFT JOIN live_room_consignment c ON c.room_id=r.id AND c.goods_id=? AND c.merchant_id=?"+
                " WHERE c.goods_id IS NOT NULL OR (p.merchant_id IS NOT NULL AND p.merchant_id<>? AND r.status IN ('preview','live')"+
                " AND (r.mode='auction' OR (r.mode='shop' AND ?<>'auction'))) ORDER BY granted DESC,r.id DESC",
                gid,item.get("merchant_id"),item.get("merchant_id"),item.get("goods_type"));
    }

    @Transactional(rollbackFor=Exception.class)
    public void consign(long gid,long rid,String token,boolean enabled) {
        long uid=live.user(token);
        Map<String,Object> item=supplier(gid,uid,true),room=live.room(rid,true);
        if(enabled) {
            LiveInventoryScope scope=LiveInventoryScope.of(db,room);
            require(scope.official && scope.value!=id(item.get("merchant_id")) && Arrays.asList("preview","live").contains(room.get("status"))
                    && ("auction".equals(room.get("mode")) || ("shop".equals(room.get("mode")) && !"auction".equals(item.get("goods_type")))),
                    "请选择可接受该商品的官方专场");
            db.update("INSERT INTO live_room_consignment(room_id,goods_id,merchant_id,granted_by) VALUES(?,?,?,?)"+
                    " ON DUPLICATE KEY UPDATE merchant_id=VALUES(merchant_id),granted_by=VALUES(granted_by)",rid,gid,item.get("merchant_id"),uid);
        } else {
            int removed=db.update("DELETE FROM live_room_consignment WHERE room_id=? AND goods_id=? AND merchant_id=?",rid,gid,item.get("merchant_id"));
            if(removed==0)return;
            db.update("DELETE FROM live_shop_featured WHERE room_id=? AND goods_id=?",rid,gid);
            db.update("DELETE FROM live_shop_goods WHERE room_id=? AND goods_id=? AND market_link=1",rid,gid);
            db.update("DELETE k FROM live_room_auction_link k JOIN auc_auction a ON a.auction_id=k.auction_id WHERE k.room_id=? AND a.goods_id=? AND k.market_link=1",rid,gid);
        }
        live.audit(rid,"user:"+uid,"goods_consignment",gid,map("enabled",enabled,"merchantId",item.get("merchant_id")),"");
        live.event(rid,"state",map("changed",true),null);
    }

    static boolean approvedSeller(LiveStore db,Long uid) {
        return uid!=null && db.count("SELECT COUNT(*) FROM auc_merchant WHERE user_id=? AND status='approved'",uid)>0;
    }
    static final String RATE_FIELD = "IF(m.user_id=?,0,COALESCE(g.distribution_rate,(SELECT sf.host_rate FROM auc_shop_funds sf WHERE sf.merchant_id=m.merchant_id),0)) host_rate";
    static void estimates(List<Map<String,Object>> rows, AuctionMapper orders, String feeKey) {
        if (rows.isEmpty()) return;
        BigDecimal fee = (BigDecimal) BusinessFees.configuration(orders.selectBusinessFeesConfig()).get(feeKey);
        for (Map<String,Object> row : rows) {
            BigDecimal price = new BigDecimal(row.get("price").toString());
            BigDecimal rate = new BigDecimal(row.get("host_rate").toString());
            row.put("estimated_commission", BusinessFees.distributionEstimate(price, fee, rate));
        }
    }

    /** Correlated public count also excludes stale bindings after the host or platform shop changes. */
    static String publicMount(String roomAlias) {
        return " LEFT JOIN live_official_room sb ON sb.room_id=sg.room_id"+
                " LEFT JOIN auc_platform_shop sp ON sp.shop_id=1 AND sp.merchant_id=sb.merchant_id"+
                " LEFT JOIN live_room_store_owner so ON so.room_id=sg.room_id WHERE sg.room_id="+roomAlias+".id"+
                " AND ((sb.room_id IS NULL AND (sg.market_link=1 OR m.user_id=COALESCE(so.owner_user_id,"+roomAlias+".host_user_id)))"+
                " OR (sp.merchant_id IS NOT NULL AND (m.merchant_id=sp.merchant_id OR (sg.market_link=1 AND "+LiveInventoryScope.grant("sg.room_id")+")))) AND ";
    }
    static String publicCount(String roomAlias) {
        String binding = publicMount(roomAlias);
        String goods="SELECT COUNT(*)"+JOIN+" JOIN live_shop_goods sg ON sg.goods_id=g.goods_id"+binding+SALE;
        String auctions="SELECT COUNT(*)"+LiveCatalogue.STORE_AUCTION+" JOIN live_room_auction_link sg ON sg.auction_id=a.auction_id"+binding+"("+roomAlias+".mode='auction' OR sg.market_link=1) AND "+LiveCatalogue.LINKABLE;
        return "(("+goods+")+("+auctions+"))";
    }
    static String publicRooms(String alias) {return "("+alias+".status IN ('preview','live') OR ("+alias+".status='ended' AND "+publicCount(alias)+">0))";}
    public static boolean available(LiveStore db,Map<String,Object> r) {
        LiveInventoryScope scope=LiveInventoryScope.of(db,r);
        return db.count("SELECT COUNT(*) FROM auc_merchant m WHERE m.status='approved' AND "+scope.condition,scope.value)>0
                || (!scope.official && count(db,r)>0);
    }
    public static long count(LiveStore db,Map<String,Object> r) {
        return db.count("SELECT "+publicCount("r")+" FROM live_room r WHERE r.id=?",r.get("id"));
    }

    public Map<String,Object> goods(long rid,String token,boolean candidates,int page,String keyword) {
        return goods(rid,token,candidates,page,keyword,false);
    }
    public Map<String,Object> goods(long rid,String token,boolean candidates,int page,String keyword,boolean market) {
        Map<String,Object> r=live.room(rid,false), u=app.optionalUser(token);
        Long uid=u==null?null:id(u.get("userId"));
        require(!"cancelled".equals(r.get("status")),"直播间已归档");
        require(!"draft".equals(r.get("status"))||(uid!=null&&uid==id(r.get("host_user_id"))),"本场尚未公开");
        if(uid!=null)live.allowed(rid,uid,"view");
        if(candidates)live.host(r,uid,false);
        LiveInventoryScope scope=LiveInventoryScope.of(db,r);
        int off=LiveCatalogue.offset(page);String search=text(keyword,100,false);
        boolean manager=uid!=null&&uid==id(r.get("host_user_id"));
        String from=JOIN+(candidates?"":" JOIN live_shop_goods s ON s.goods_id=g.goods_id AND s.room_id=?")+" WHERE "+(!candidates&&manager?"1=1":SALE);
        List<Object> args=new ArrayList<>();if(!candidates)args.add(rid);
        boolean seller = manager && approvedSeller(db,uid);
        boolean allStores = candidates && market && !scope.official;
        require(!allStores || seller,"请先完成开店入驻再选取其他店铺商品");
        if (!allStores) {
            from += " AND " + (candidates ? scope.selectable(rid) : scope.mounted("s"));
            args.add(scope.value);
        }
        // Hosts may remove delisted links, but another supplier's unpublished edits stay private.
        if (!candidates && manager) {
            from += " AND (" + scope.condition + " OR " + SALE + " OR s.market_link=1 AND g.audit_status='approved')";
            args.add(scope.value);
        }
        if(!search.isEmpty()){from+=" AND (g.title LIKE ? OR CAST(g.goods_id AS CHAR)=? OR m.name LIKE ?)";args.add("%"+search+"%");args.add(search);args.add("%"+search+"%");}
        long total=db.count("SELECT COUNT(*)"+from,args.toArray());
        Map<String,Object> shown=preview(db,r);
        List<Object> query=new ArrayList<>();if(seller)query.add(uid);query.add(rid);query.add(shown==null?0:shown.get("goods_id"));query.addAll(args);query.add(off);
        List<Map<String,Object>> rows=db.list("SELECT "+FIELDS+(seller?","+RATE_FIELD:"")+",("+SALE+") available,EXISTS(SELECT 1 FROM live_shop_goods x WHERE x.room_id=? AND x.goods_id=g.goods_id) linked,(g.goods_id=?) featured"+from+" ORDER BY g.updated_at DESC,g.goods_id DESC LIMIT 20 OFFSET ?",query.toArray());
        if(seller) estimates(rows,orders,"mallCommissionRate");
        return map("rows",rows,"total",total,"pageNum",page,"marketAllowed",seller&&!scope.official,"officialShop",scope.official);
    }
    public static Map<String,Object> preview(LiveStore db,Map<String,Object> r) {
        LiveInventoryScope scope=LiveInventoryScope.of(db,r);
        return db.one("SELECT "+FIELDS+JOIN+" JOIN live_shop_goods s ON s.goods_id=g.goods_id LEFT JOIN live_shop_featured f ON f.room_id=s.room_id AND f.goods_id=g.goods_id WHERE s.room_id=? AND "+scope.mounted("s")+" AND "+SALE+" ORDER BY (f.goods_id IS NOT NULL) DESC,g.updated_at DESC,g.goods_id DESC LIMIT 1",r.get("id"),scope.value);
    }
    @Transactional(rollbackFor=Exception.class)
    public void attach(long rid,String token,Map<String,Object> body) {
        long uid=live.user(token),gid=id(body.get("goodsId"));
        require(body.get("enabled") instanceof Boolean,"请选择上架或移除");
        Map<String,Object> g=orders.lockGoodsById(gid),r=live.room(rid,true);
        live.host(r,uid,false);live.allowed(rid,uid,"view");
        require(!"cancelled".equals(r.get("status")),"直播间已归档");
        LiveInventoryScope scope=LiveInventoryScope.of(db,r);
        if(Boolean.TRUE.equals(body.get("enabled"))) {
            boolean market=Boolean.TRUE.equals(body.get("market")) && !scope.official;
            Map<String,Object> product=db.one("SELECT ("+scope.condition+") own"+JOIN+" WHERE g.goods_id=? AND "+SALE+
                    (market?"":" AND "+scope.selectable(rid)),market?new Object[]{scope.value,gid}:new Object[]{scope.value,gid,scope.value});
            require(g!=null && product!=null,"请选择本场可用、已审核上架且有库存的商品");
            int external=yes(product.get("own"))?0:1;
            require(scope.official || external==0 || approvedSeller(db,uid),"请先完成开店入驻再添加其他店铺商品");
            db.update("INSERT INTO live_shop_goods(room_id,goods_id,market_link) VALUES(?,?,?) ON DUPLICATE KEY UPDATE market_link=VALUES(market_link)",rid,gid,external);
        } else {
            db.update("DELETE FROM live_shop_goods WHERE room_id=? AND goods_id=?",rid,gid);
            db.update("DELETE FROM live_shop_featured WHERE room_id=? AND goods_id=?",rid,gid);
        }
        live.audit(rid,"user:"+uid,"shop_goods",gid,body,"");live.event(rid,"state",map("changed",true),null);
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> importGoods(long rid,String token) {
        long uid=live.user(token);Map<String,Object> r=live.room(rid,true);
        live.host(r,uid,false);live.allowed(rid,uid,"view");
        require(!"cancelled".equals(r.get("status")),"直播间已归档");
        LiveInventoryScope scope=LiveInventoryScope.of(db,r);
        // Placement only: a plain snapshot read avoids acquiring inventory locks after the room lock.
        // Public display and checkout always recheck current stock, approval and seller ownership.
        List<Map<String,Object>> eligible=db.list("SELECT g.goods_id"+JOIN+" WHERE "+scope.condition+" AND "+SALE+" ORDER BY g.goods_id",scope.value);
        int added=0;
        for(Map<String,Object> g:eligible)added+=db.update("INSERT IGNORE INTO live_shop_goods(room_id,goods_id) VALUES(?,?)",rid,g.get("goods_id"));
        long total=db.count("SELECT COUNT(*)"+JOIN+" JOIN live_shop_goods s ON s.goods_id=g.goods_id WHERE s.room_id=? AND "+scope.mounted("s"),rid,scope.value);
        live.audit(rid,"user:"+uid,"shop_import",rid,map("added",added,"total",total),"");
        if(added>0)live.event(rid,"state",map("changed",true),null);
        return map("added",added,"total",total);
    }
    @Transactional(rollbackFor=Exception.class)
    public void feature(long rid,String token,Map<String,Object> body) {
        long uid=live.user(token),gid=id(body.get("goodsId"));
        Map<String,Object> g=orders.lockGoodsById(gid),r=live.room(rid,true);
        live.host(r,uid,false);live.allowed(rid,uid,"view");
        require(!"cancelled".equals(r.get("status")),"直播间已归档");
        LiveInventoryScope scope=LiveInventoryScope.of(db,r);
        require(g!=null&&db.count("SELECT COUNT(*)"+JOIN+" JOIN live_shop_goods s ON s.goods_id=g.goods_id WHERE s.room_id=? AND g.goods_id=? AND "+scope.mounted("s")+" AND "+SALE,rid,gid,scope.value)==1,"请选择本直播间已挂载、已上架且有库存的商品");
        db.update("INSERT INTO live_shop_featured(room_id,goods_id) VALUES(?,?) ON DUPLICATE KEY UPDATE goods_id=VALUES(goods_id),updated_at=CURRENT_TIMESTAMP(3)",rid,gid);
        live.audit(rid,"user:"+uid,"shop_featured",gid,body,"");live.event(rid,"state",map("changed",true),null);
    }
    @Transactional(rollbackFor=Exception.class)
    public List<Map<String,Object>> purchase(long rid,String token,String key,Map<String,Object> body) {
        long uid=live.user(token);
        require(key!=null&&key.matches("[A-Za-z0-9-]{16,40}"),"下单请求标识无效");
        require(body.get("items") instanceof List,"请选择商品规格和数量");
        List<?> items=(List<?>)body.get("items");require(!items.isEmpty()&&items.size()<=100,"商品明细无效");
        long gid=0;
        for(Object item:items){require(item instanceof Map,"商品明细无效");long current=id(((Map<?,?>)item).get("goodsId"));require(gid==0||gid==current,"请逐件购买直播商品");gid=current;}
        // Match normal checkout's inventory-first lock order. Unmount and mode changes serialize on room.
        Map<String,Object> g=orders.lockGoodsById(gid),r=live.room(rid,true);
        String requestKey="live-shop:"+rid+":"+key;
        live.allowed(rid,uid,"view");
        // A response may be lost after the last unit was reserved or the room ended.
        // Return the buyer's original order before rechecking availability.
        boolean retry=orders.selectIdempotency(uid,"create_order",requestKey)!=null;
        if(!retry) {
            require(Arrays.asList("preview","live","ended").contains(r.get("status")),"本场尚未公开或已归档");
            LiveInventoryScope scope=LiveInventoryScope.of(db,r);
            require(g!=null&&db.count("SELECT COUNT(*)"+JOIN+" JOIN live_shop_goods s ON s.goods_id=g.goods_id WHERE s.room_id=? AND g.goods_id=? AND "+scope.mounted("s")+" AND "+SALE,rid,gid,scope.value)==1,"该商品已移出直播间、下架或售罄，请重新选择");
        }
        List<Map<String,Object>> result=app.createOrder(token,requestKey,body);
        for(Map<String,Object> order:result) {
            long oid=id(order.get("orderId"));
            if(retry) {
                require(db.count("SELECT COUNT(*) FROM live_shop_order WHERE order_id=? AND room_id=?",oid,rid)==1,"订单场次不匹配");
            } else {
                db.update("INSERT INTO live_shop_order(order_id,room_id) VALUES(?,?)",oid,rid);
                require(orders.assignShopHost(oid,rid)==1,"订单分销快照创建失败");
            }
        }
        return result;
    }
}
