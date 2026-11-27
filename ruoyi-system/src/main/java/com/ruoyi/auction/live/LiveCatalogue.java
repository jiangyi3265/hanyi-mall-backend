package com.ruoyi.auction.live;

import java.util.*;
import java.sql.Timestamp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Schedules, reservations and full histories share the same ownership rules as live rooms. */
@Service
public class LiveCatalogue {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired LiveAuctionService auctions;
    @Autowired com.ruoyi.auction.mapper.AuctionMapper orders;
    @Autowired com.ruoyi.auction.service.AuctionAppService app;
    static int offset(int page) {require(page>=1&&page<=100000,"页码无效");return (page-1)*20;}
    static Timestamp planned(Object value) {
        if(value==null||"".equals(value))return null;
        try {long ms=Long.parseLong(value.toString());require(ms>0&&ms<4102444800000L,"计划时间无效");return new Timestamp(ms);}
        catch(NumberFormatException e){throw new com.ruoyi.common.exception.ServiceException("计划时间须为时间戳");}
    }
    private void visible(long rid,String token) {
        Map<String,Object> r=live.room(rid,false),u=app.optionalUser(token);
        Long uid=u==null?null:id(u.get("userId"));
        require(!"draft".equals(r.get("status"))||(uid!=null&&uid==id(r.get("host_user_id"))),"本场尚未公开");
        if(uid!=null)live.allowed(rid,uid,"view");
    }
    @Transactional(rollbackFor=Exception.class)
    public void schedule(long rid,String token,boolean admin,String actor,Map<String,Object> b) {
        Map<String,Object> r=live.room(rid,true);live.host(r,admin?null:live.user(token),admin);
        require(Arrays.asList("draft","preview").contains(r.get("status")),"只能修改未开播场次的计划");
        Timestamp time=planned(b.get("plannedAt"));require(time==null||time.getTime()>db.now(),"计划开播时间须晚于当前时间");
        db.update("INSERT INTO live_schedule(room_id,planned_at) VALUES(?,?) ON DUPLICATE KEY UPDATE planned_at=VALUES(planned_at)",rid,time);
        LiveShowcase.notifyRoom(db,rid,"session_rescheduled","schedule:"+(time==null?"unset":time.getTime()));
        live.audit(rid,admin?actor:"user:"+live.user(token),"schedule_room",rid,map("plannedAt",time),"");live.event(rid,"state",map("changed",true),null);
    }
    @Transactional(rollbackFor=Exception.class)
    public void detail(long rid,long aid,String token,boolean admin,String actor,Map<String,Object> b) {
        // Keep the auction-before-room lock order used by bidding and auction control.
        Map<String,Object> a=orders.lockAuctionById(aid),r=live.room(rid,true);live.host(r,admin?null:live.user(token),admin);
        require(a!=null&&db.count("SELECT COUNT(*) FROM live_lot WHERE room_id=? AND auction_id=?",rid,aid)==1,"拍品不属于本场");
        require("preview".equals(a.get("status")),"只能编辑未开拍的拍品");
        Timestamp time=planned(b.get("plannedAt"));require(time==null||time.getTime()>db.now(),"计划开拍时间须晚于当前时间");
        String en=text(b.get("title_en"),160,false),desc=text(b.get("description_en"),10000,false);
        int seconds=integer(b.getOrDefault("duration_seconds",120),10,86400);
        db.update("INSERT INTO live_lot_detail(auction_id,planned_at,title_en,description_en,duration_seconds) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE planned_at=VALUES(planned_at),title_en=VALUES(title_en),description_en=VALUES(description_en),duration_seconds=VALUES(duration_seconds)",aid,time,en,desc,seconds);
        live.audit(rid,admin?actor:"user:"+live.user(token),"edit_lot_detail",aid,map("plannedAt",time,"duration",seconds),"");
        notifyLot(db,rid,aid,"rescheduled","schedule:"+(time==null?"unset":time.getTime()));
        LiveShowcase.notifyRoom(db,rid,"catalogue_changed","lot:"+aid+":"+db.now());
        live.event(rid,"state",map("changed",true),null);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> candidates(long rid,String token,int page) {
        long uid=live.user(token);Map<String,Object> r=live.room(rid,false);live.host(r,uid,false);LiveInventoryScope scope=LiveInventoryScope.of(db,r);int off=offset(page);
        String from=" FROM auc_auction a JOIN auc_goods g ON g.goods_id=a.goods_id JOIN auc_merchant m ON m.merchant_id=g.merchant_id WHERE "+scope.condition+" AND m.status='approved' AND a.status='preview' AND g.audit_status='approved' AND g.status='on_sale' AND g.storefront_hidden=0 AND g.stock=1 AND g.has_skus=0 AND NOT EXISTS(SELECT 1 FROM live_lot l WHERE l.auction_id=a.auction_id) AND NOT EXISTS(SELECT 1 FROM auc_deposit d WHERE d.auction_id=a.auction_id) AND NOT EXISTS(SELECT 1 FROM auc_bid b WHERE b.auction_id=a.auction_id)";
        return map("total",db.count("SELECT COUNT(*)"+from,scope.value),"rows",db.list("SELECT a.auction_id,g.title,g.cover_image,a.start_price,a.deposit_amount,a.bid_increment"+from+" ORDER BY a.auction_id DESC LIMIT 20 OFFSET ?",scope.value,off),"pageNum",page);
    }
    /** Show current inventory, including why an item cannot be used. Never silently omit new drafts. */
    @Transactional(readOnly=true)
    public Map<String,Object> goods(long rid,String token,int page,String keyword) {
        long uid=live.user(token);Map<String,Object> room=live.room(rid,false);live.host(room,uid,false);
        require(!"ended".equals(room.get("status")),"已结束直播间不能增加拍品");
        LiveInventoryScope scope=LiveInventoryScope.of(db,room);
        int off=offset(page);String search=text(keyword,100,false);
        String allowed=scope.official ? "("+scope.condition+" OR ("+LiveInventoryScope.grant(Long.toString(rid))+" AND "+LINKABLE+"))" : scope.condition;
        String from=" FROM auc_goods g JOIN auc_merchant m ON m.merchant_id=g.merchant_id LEFT JOIN auc_auction a ON a.goods_id=g.goods_id LEFT JOIN live_lot l ON l.auction_id=a.auction_id WHERE "+allowed+" AND m.status='approved'";
        List<Object> params=new ArrayList<>();params.add(scope.value);
        if(!search.isEmpty()){from+=" AND (g.title LIKE ? OR CAST(g.goods_id AS CHAR)=?)";params.add("%"+search+"%");params.add(search);}
        long total=db.count("SELECT COUNT(*)"+from,params.toArray());boolean seller=LiveShop.approvedSeller(db,uid);if(seller)params.add(0,uid);params.add(0,scope.value);params.add(off);
        List<Map<String,Object>> rows=db.list("SELECT NOT ("+scope.condition+") consigned,g.goods_id,g.title,g.cover_image,COALESCE(GREATEST(a.current_price,a.start_price),g.price) price"+(seller?","+LiveShop.RATE_FIELD:"")+",m.name store_name,g.stock,g.has_skus,g.goods_type,g.status,g.audit_status,g.storefront_hidden,g.updated_at,a.auction_id,a.status auction_status,a.start_price,a.deposit_amount,a.bid_increment,l.room_id,EXISTS(SELECT 1 FROM live_room_auction_link k WHERE k.room_id="+rid+" AND k.auction_id=a.auction_id) store_linked,("+LINKABLE+") linkable,EXISTS(SELECT 1 FROM auc_deposit d WHERE d.auction_id=a.auction_id) has_deposits,EXISTS(SELECT 1 FROM auc_bid b WHERE b.auction_id=a.auction_id) has_bids"+from+" ORDER BY g.updated_at DESC,g.goods_id DESC LIMIT 20 OFFSET ?",params.toArray());
        if(seller)LiveShop.estimates(rows,orders,"auctionCommissionRate");
        for(Map<String,Object> row:rows) row.put("availability",availability(row));
        return map("rows",rows,"total",total,"pageNum",page,"officialShop",scope.official,"canEditGoods",!scope.official && scope.value==uid,"stores",db.list("SELECT merchant_id,name FROM auc_merchant m WHERE "+scope.condition+" AND status='approved' ORDER BY merchant_id",scope.value));
    }
    static String availability(Map<String,Object> row) {
        if(yes(row.get("consigned")))return "consigned_link";
        if(row.get("room_id")!=null)return "linked";
        if(row.get("auction_id")!=null&&!"preview".equals(row.get("auction_status")))return "auction_"+row.get("auction_status");
        if(!"approved".equals(row.get("audit_status")))return "review_"+row.get("audit_status");
        if(yes(row.get("storefront_hidden")))return "hidden";
        if(!"on_sale".equals(row.get("status")))return "not_on_sale";
        if(!"auction".equals(row.get("goods_type")))return "not_auction";
        if(!"1".equals(String.valueOf(row.get("stock")))||yes(row.get("has_skus")))return "not_single";
        if(row.get("auction_id")==null)return "create";
        if(yes(row.get("has_deposits"))||yes(row.get("has_bids")))return "auction_locked";
        return "attach";
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> createLot(long rid,String token,Map<String,Object>b) {
        long uid=live.user(token);
        // Create and attach in one transaction: a half-created ordinary auction must never auto-start.
        Map<String,Object> room=live.room(rid,false);live.host(room,uid,false);
        require(!"ended".equals(room.get("status")),"已结束直播间不能增加拍品");
        int duration=integer(b.getOrDefault("durationSeconds",120),10,86400);
        Map<String,Object> input=new HashMap<>(b);
        if(b.containsKey("liveStartAt")||b.containsKey("liveEndAt")) {
            Timestamp start=planned(b.get("liveStartAt")),end=planned(b.get("liveEndAt"));
            require(start!=null&&end!=null,"请填写起拍和结束时间");
            java.time.ZoneId zone=java.time.ZoneId.of("Asia/Shanghai");
            java.time.format.DateTimeFormatter format=java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
            input.put("startTime",start.toInstant().atZone(zone).format(format));
            input.put("endTime",end.toInstant().atZone(zone).format(format));
        }
        Map<String,Object> created=app.createRoomAuction(token,rid,input);
        long aid=id(created.get("auctionId"));
        attach(rid,token,map("auctionId",aid,"depositAmount",created.get("depositAmount"),"bidIncrement",created.get("bidIncrement")));
        Object start=created.get("startTime");
        Timestamp time=Timestamp.valueOf((java.time.LocalDateTime)start);
        db.update("INSERT INTO live_lot_detail(auction_id,planned_at,duration_seconds) VALUES(?,?,?)",aid,time,duration);
        return created;
    }
    @Transactional(rollbackFor=Exception.class)
    public void attach(long rid,String token,Map<String,Object> b) {
        long uid=live.user(token),aid=id(b.get("auctionId"));Map<String,Object> a=orders.lockAuctionById(aid);
        Map<String,Object> r=live.room(rid,true);live.host(r,uid,false);LiveInventoryScope scope=LiveInventoryScope.of(db,r);
        require(!"appraisal".equals(r.get("mode")),"固定鉴宝岗位不能关联竞拍拍品");
        require(a!=null&&db.count("SELECT COUNT(*) FROM auc_merchant m WHERE merchant_id=? AND "+scope.condition+" AND status='approved'",a.get("merchantId"),scope.value)==1,"只能关联本店已审核拍品");
        auctions.attach(rid,b,"user:"+uid);
    }
    static final String STORE_AUCTION = " FROM auc_auction a JOIN auc_goods g ON g.goods_id=a.goods_id JOIN auc_merchant m ON m.merchant_id=g.merchant_id ";
    static final String VISIBLE_STORE_AUCTION = "m.status='approved' AND g.storefront_hidden=0 AND g.audit_status='approved' AND g.status='on_sale' AND g.stock>0 AND NOT EXISTS(SELECT 1 FROM live_lot ll JOIN live_room source ON source.id=ll.room_id WHERE ll.auction_id=a.auction_id AND source.status NOT IN ('preview','live'))";
    static final String LINKABLE = VISIBLE_STORE_AUCTION + " AND a.status IN ('preview','running')";

    static boolean hasOngoingStoreAuction(LiveStore db, Map<String,Object> room) {
        LiveInventoryScope scope=LiveInventoryScope.of(db,room);
        return db.one("SELECT 1"+STORE_AUCTION+" JOIN live_room_auction_link k ON k.auction_id=a.auction_id"+
                " WHERE k.room_id=? AND "+scope.mounted("k")+" AND "+VISIBLE_STORE_AUCTION+
                " AND (a.status='paused' OR (a.status='running' AND a.start_time<=NOW() AND a.end_time>NOW())) LIMIT 1",
                room.get("id"),scope.value)!=null;
    }

    static List<Map<String,Object>> storeAuctionLinks(LiveStore db, Map<String,Object> room) {
        LiveInventoryScope scope=LiveInventoryScope.of(db,room);
        return db.list("SELECT a.auction_id,GREATEST(a.start_price,a.current_price) current_price,a.status,g.title,g.cover_image"+STORE_AUCTION+
                " JOIN live_room_auction_link k ON k.auction_id=a.auction_id WHERE k.room_id=? AND (?='auction' OR k.market_link=1) AND "+scope.mounted("k")+" AND "+LINKABLE+
                " ORDER BY (a.status='running') DESC,a.auction_id DESC",room.get("id"),room.get("mode"),scope.value);
    }

    /** The same mounted inventory and supplier authorization used by the public room shelf. */
    static List<Map<String,Object>> auctionRooms(LiveStore db,long aid,Long viewer) {
        return db.list("SELECT r.id room_id,r.status room_status,a.status"+STORE_AUCTION+
                " JOIN live_room_auction_link sg ON sg.auction_id=a.auction_id JOIN live_room r ON r.id=sg.room_id"+
                LiveShop.publicMount("r")+LINKABLE+" AND a.auction_id=? AND (r.mode='auction' OR sg.market_link=1) AND r.status IN ('preview','live')"+
                " AND NOT EXISTS(SELECT 1 FROM live_restriction b WHERE b.user_id=? AND b.room_id IN (0,r.id) AND b.blocked=1)"+
                " ORDER BY (r.status='live') DESC,(r.mode='auction') DESC,r.id DESC",aid,viewer);
    }

    // A buyer already watching the lot can still see the hammer price after stock is reserved.
    static Map<String,Object> finishedStoreLot(LiveStore db,long rid,long aid) {
        return db.one("SELECT a.auction_id,a.status"+STORE_AUCTION+
                " JOIN live_room_auction_link sg ON sg.auction_id=a.auction_id JOIN live_room r ON r.id=sg.room_id"+
                LiveShop.publicMount("r")+"r.id=? AND a.auction_id=? AND a.status IN ('success','failed','cancelled')"+
                " AND g.audit_status='approved' AND g.storefront_hidden=0 AND m.status='approved' AND (r.mode='auction' OR sg.market_link=1)",rid,aid);
    }

    public Map<String,Object> shopAuctions(long rid,String token,boolean candidates,int page,String keyword) {
        return shopAuctions(rid,token,candidates,page,keyword,true);
    }

    public Map<String,Object> shopAuctions(long rid,String token,boolean candidates,int page,String keyword,boolean market) {
        Map<String,Object> room=live.room(rid,false);
        require(!"cancelled".equals(room.get("status")),"直播间已归档");
        visible(rid,token);
        Map<String,Object> user=app.optionalUser(token);
        Long uid=user==null?null:id(user.get("userId"));
        boolean manager=uid!=null && uid==id(room.get("host_user_id"));
        if(candidates) live.host(room,uid,false);
        LiveInventoryScope scope=LiveInventoryScope.of(db,room);
        List<Object> args=new ArrayList<>();args.add(rid);
        String from=STORE_AUCTION+" LEFT JOIN live_room_auction_link k ON k.auction_id=a.auction_id AND k.room_id=? WHERE "+LINKABLE;
        boolean seller=manager && LiveShop.approvedSeller(db,uid);
        if(!candidates || !market || scope.official || !seller) {
            from+=" AND "+(candidates?scope.selectable(rid):scope.mounted("k"));args.add(scope.value);
        }
        if(!candidates) {
            from+=" AND k.room_id IS NOT NULL AND (?='auction' OR k.market_link=1)";
            args.add(room.get("mode"));
        }
        String search=text(keyword,100,false);
        if(!search.isEmpty()) {
            from+=" AND (g.title LIKE ? OR m.name LIKE ? OR CAST(g.goods_id AS CHAR)=? OR CAST(a.auction_id AS CHAR)=?)";
            args.add("%"+search+"%");args.add("%"+search+"%");args.add(search);args.add(search);
        }
        long total=db.count("SELECT COUNT(*)"+from,args.toArray());
        if(seller)args.add(0,uid);
        args.add(offset(page));
        String fields="g.goods_id,g.title,g.cover_image,m.name store_name,a.auction_id,a.status auction_status,GREATEST(a.start_price,a.current_price) price,(k.room_id IS NOT NULL) linked";
        List<Map<String,Object>> rows=db.list("SELECT "+fields+(seller?","+LiveShop.RATE_FIELD:"")+from+" ORDER BY a.auction_id DESC LIMIT 20 OFFSET ?",args.toArray());
        if(seller)LiveShop.estimates(rows,orders,"auctionCommissionRate");
        return map("rows",rows,"total",total,"pageNum",page,"marketAllowed",seller&&!scope.official,"officialShop",scope.official);
    }

    @Transactional(rollbackFor=Exception.class)
    public void storeAuctionLink(long rid,long aid,String token,boolean show) {
        storeAuctionLink(rid,aid,token,show,false);
    }
    @Transactional(rollbackFor=Exception.class)
    public void storeAuctionLink(long rid,long aid,String token,boolean show,boolean market) {
        long uid=live.user(token);
        if(show)orders.lockAuctionById(aid);
        Map<String,Object> room=live.room(rid,true);
        live.host(room,uid,false);live.allowed(rid,uid,"view");
        LiveInventoryScope scope=LiveInventoryScope.of(db,room);
        boolean showcase=market && !scope.official;
        require((showcase || "auction".equals(room.get("mode"))) && !"cancelled".equals(room.get("status")) &&
                (showcase || !"ended".equals(room.get("status"))),"本场当前不能管理商城拍品链接");
        if(show) {
            String allowed=showcase?"":" AND "+scope.selectable(rid);
            Map<String,Object> item=db.one("SELECT ("+scope.condition+") own"+STORE_AUCTION+" WHERE a.auction_id=? AND "+LINKABLE+allowed,
                    showcase?new Object[]{scope.value,aid}:new Object[]{scope.value,aid,scope.value});
            require(item!=null,"请选择本场可用、已上架的商城预展或在拍拍品");
            require(scope.official || yes(item.get("own")) || LiveShop.approvedSeller(db,uid),"请先完成开店入驻再添加其他店铺拍品");
            db.update("INSERT INTO live_room_auction_link(room_id,auction_id,market_link) VALUES(?,?,?) ON DUPLICATE KEY UPDATE market_link=VALUES(market_link)",rid,aid,showcase||!yes(item.get("own"))?1:0);
        } else db.update("DELETE FROM live_room_auction_link WHERE room_id=? AND auction_id=?",rid,aid);
        live.event(rid,"state",map("changed",true),null);
    }

    @Transactional(rollbackFor=Exception.class)
    public void reserve(long rid,long aid,String token,boolean enabled) {
        long uid=live.user(token);Map<String,Object>a=orders.lockAuctionById(aid);visible(rid,token);
        require(a!=null&&db.count("SELECT COUNT(*) FROM live_lot WHERE room_id=? AND auction_id=?",rid,aid)==1,"拍品不属于本场");
        require(!enabled||("preview".equals(a.get("status"))&&!"ended".equals(live.room(rid,false).get("status"))),"该拍品已开拍或结束");
        db.update("INSERT INTO live_reservation(user_id,auction_id,active) VALUES(?,?,?) ON DUPLICATE KEY UPDATE active=VALUES(active)",uid,aid,enabled);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> bids(long rid,long aid,String token,int page) {
        visible(rid,token);int off=offset(page);
        require(db.count("SELECT COUNT(*) FROM live_lot WHERE room_id=? AND auction_id=?",rid,aid)==1
                || orders.countStoreAuctionLink(aid,rid)==1 || finishedStoreLot(db,rid,aid)!=null,"拍品不属于本场");
        return map("rows",db.list("SELECT b.bid_id,b.amount,b.status,UNIX_TIMESTAMP(b.created_at)*1000 created_ms,CONCAT(LEFT(u.nickname,1),'***') nickname FROM auc_bid b JOIN auc_user u ON u.user_id=b.user_id WHERE b.auction_id=? ORDER BY b.bid_id DESC LIMIT 20 OFFSET ?",aid,off),"total",db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=?",aid),"pageNum",page);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> mine(String token,String status,int page) {
        live.available();long uid=live.user(token);int off=offset(page);
        require(Arrays.asList("all","ongoing","won","unsold","lost","reserved").contains(status),"竞拍筛选无效");
        String filter="";
        if("ongoing".equals(status))filter=" AND a.status IN ('preview','running','paused')";
        if("won".equals(status))filter=" AND a.status='success' AND a.winner_user_id="+uid;
        if("lost".equals(status))filter=" AND a.status='success' AND COALESCE(a.winner_user_id,0)<>"+uid;
        if("unsold".equals(status))filter=" AND a.status='failed'";
        if("reserved".equals(status))filter=" AND v.active=1";
        String from=" FROM live_lot l JOIN live_room r ON r.id=l.room_id JOIN auc_auction a ON a.auction_id=l.auction_id JOIN auc_goods g ON g.goods_id=a.goods_id LEFT JOIN live_lot_detail x ON x.auction_id=a.auction_id LEFT JOIN auc_deposit d ON d.auction_id=a.auction_id AND d.user_id=? LEFT JOIN live_reservation v ON v.auction_id=a.auction_id AND v.user_id=? WHERE r.status<>'draft' AND (d.deposit_id IS NOT NULL OR v.active=1 OR EXISTS(SELECT 1 FROM auc_bid b WHERE b.auction_id=a.auction_id AND b.user_id=?))"+filter;
        List<Map<String,Object>> rows=db.list("SELECT a.auction_id,l.room_id,g.title,x.title_en,g.cover_image,a.current_price,a.status,a.winner_user_id=? won,UNIX_TIMESTAMP(x.planned_at)*1000 planned_ms,d.amount deposit_amount,d.status deposit_status,d.forfeited_amount,COALESCE(v.active,0) reserved,(SELECT MAX(o.order_id) FROM auc_order o WHERE o.auction_id=a.auction_id AND o.user_id=?) order_id"+from+" ORDER BY a.auction_id DESC LIMIT 20 OFFSET ?",uid,uid,uid,uid,uid,off);
        return map("rows",rows,"total",db.count("SELECT COUNT(*)"+from,uid,uid,uid),"pageNum",page);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> notices(String token,int page) {
        live.available();long uid=live.user(token);int off=offset(page);
        return map("rows",db.list("SELECT * FROM (SELECT id,auction_id,room_id,kind,title,title_en,read_at,UNIX_TIMESTAMP(created_at)*1000 created_ms,'lot' source FROM live_notice WHERE user_id=? UNION ALL SELECT id,NULL auction_id,room_id,kind,title,title_en,read_at,UNIX_TIMESTAMP(created_at)*1000 created_ms,'session' source FROM live_session_notice WHERE user_id=?) n ORDER BY created_ms DESC,source,id DESC LIMIT 20 OFFSET ?",uid,uid,off),"total",db.count("SELECT (SELECT COUNT(*) FROM live_notice WHERE user_id=?)+(SELECT COUNT(*) FROM live_session_notice WHERE user_id=?)",uid,uid),"unread",db.count("SELECT (SELECT COUNT(*) FROM live_notice WHERE user_id=? AND read_at IS NULL)+(SELECT COUNT(*) FROM live_session_notice WHERE user_id=? AND read_at IS NULL)",uid,uid),"pageNum",page);
    }
    public void readSessionNotice(String token,long notice) {live.available();db.update("UPDATE live_session_notice SET read_at=COALESCE(read_at,CURRENT_TIMESTAMP(3)) WHERE id=? AND user_id=?",notice,live.user(token));}
    public void readNotice(String token,long notice) {live.available();db.update("UPDATE live_notice SET read_at=COALESCE(read_at,CURRENT_TIMESTAMP(3)) WHERE id=? AND user_id=?",notice,live.user(token));}
    @Transactional(readOnly=true)
    public Map<String,Object> ranking(long rid,String token,String kind,int page) {
        visible(rid,token);require(live.rankingEnabled(),"贡献榜已关闭");return rankingRows(rid,kind,page);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> adminRanking(long rid,String kind,int page) {
        live.room(rid,false);return rankingRows(rid,kind,page);
    }
    private Map<String,Object> rankingRows(long rid,String kind,int page) {
        int off=offset(page);require(Arrays.asList("all","paid").contains(kind),"榜单类型无效");
        String where=" FROM live_entry e JOIN auc_user u ON u.user_id=e.user_id WHERE e.room_id=? AND e.ranked=1 AND e.status IN ('connected','completed')"+("paid".equals(kind)?" AND e.kind='paid'":"");
        // L6 gifts pin their senders to the top of the room ranking (requirement: 榜单置顶).
        return map("rows",LiveGiftMembership.badgeRanks(db.list("SELECT CONCAT(LEFT(u.nickname,1),'***') nickname,SUM(e.points) points,COUNT(*) services,MAX(e.kind='gift' AND e.priority=6) pinned,"+LiveGiftMembership.RANK_SCORE+where+" GROUP BY e.room_id,e.user_id,u.nickname ORDER BY pinned DESC,points DESC,MIN(e.id) LIMIT 20 OFFSET ?",rid,off)),"total",db.count("SELECT COUNT(DISTINCT e.user_id)"+where,rid),"pageNum",page);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> lotReminder(long aid,String token) {
        return lotReminder(aid,token,null);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> lotReminder(long aid,String token,Long sourceRoomId) {
        if(!live.enabled())return map("live",false);
        Map<String,Object> u=app.optionalUser(token);
        Long uid=u==null?null:id(u.get("userId"));
        Map<String,Object> lot=db.one("SELECT l.room_id,a.status,r.status room_status,UNIX_TIMESTAMP(x.planned_at)*1000 planned_ms"+
                " FROM live_lot l JOIN auc_auction a ON a.auction_id=l.auction_id JOIN auc_goods g ON g.goods_id=a.goods_id"+
                " JOIN live_room r ON r.id=l.room_id LEFT JOIN live_lot_detail x ON x.auction_id=l.auction_id"+
                " WHERE l.auction_id=? AND r.mode='auction' AND r.status IN ('preview','live') AND g.storefront_hidden=0"+
                " AND NOT EXISTS(SELECT 1 FROM live_restriction b WHERE b.user_id=? AND b.room_id IN (0,r.id) AND b.blocked=1)",aid,uid);
        List<Map<String,Object>> links=auctionRooms(db,aid,uid);
        Map<String,Object> selected=lot!=null?lot:links.isEmpty()?null:links.get(0);
        if(sourceRoomId!=null && (lot==null || id(lot.get("room_id"))!=sourceRoomId.longValue())) {
            for(Map<String,Object> link:links)if(id(link.get("room_id"))==sourceRoomId.longValue()){selected=link;break;}
        }
        if(selected==null)return map("live",false);
        boolean storeLinked=selected!=lot;
        boolean reserved=!storeLinked&&uid!=null&&db.count("SELECT COUNT(*) FROM live_reservation WHERE user_id=? AND auction_id=? AND active=1",uid,aid)>0;
        return map("live",true,"roomId",selected.get("room_id"),"status",selected.get("status"),"roomStatus",selected.get("room_status"),
                "storeLinked",storeLinked,"plannedMs",selected.get("planned_ms"),"reserved",reserved);
    }
    // Immutable inbox events survive reconnect/restart; duplicate scheduler delivery is harmless.
    static void notifyLot(LiveStore db,long rid,long aid,String kind,String key) {
        db.update("INSERT IGNORE INTO live_notice(user_id,auction_id,room_id,kind,event_key,title,title_en) SELECT v.user_id,v.auction_id,?, ?,?,g.title,COALESCE(x.title_en,'') FROM live_reservation v JOIN auc_auction a ON a.auction_id=v.auction_id JOIN auc_goods g ON g.goods_id=a.goods_id LEFT JOIN live_lot_detail x ON x.auction_id=a.auction_id WHERE v.auction_id=? AND v.active=1",rid,kind,key,aid);
    }
    @Scheduled(fixedDelay=15000,initialDelay=20000)
    public void remind() {
        if(!live.enabled())return;
        for(Map<String,Object> a:db.list("SELECT l.room_id,l.auction_id,UNIX_TIMESTAMP(x.planned_at)*1000 planned_ms FROM live_lot l JOIN live_lot_detail x ON x.auction_id=l.auction_id JOIN auc_auction a ON a.auction_id=l.auction_id JOIN live_room r ON r.id=l.room_id WHERE r.status IN ('preview','live') AND a.status='preview' AND x.planned_at BETWEEN NOW() AND DATE_ADD(NOW(),INTERVAL 5 MINUTE)"))
            notifyLot(db,id(a.get("room_id")),id(a.get("auction_id")),"starting_soon","soon:"+a.get("planned_ms"));
    }
}
