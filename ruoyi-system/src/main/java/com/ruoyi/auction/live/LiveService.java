package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.*;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Room -> entry -> order -> wallet is the common lock order. Provider I/O is never done here. */
@Service
public class LiveService {
    @Autowired LiveStore db;
    @Autowired AuctionAppService app;
    @Autowired AuctionMapper orders;
    @Autowired LiveCommerce commerce;
    @Value("${live.enabled:false}") private boolean enabled;
    @Autowired LiveMediaConfiguration media;
    @Autowired LiveCallClock calls;
    @Autowired LiveRoomDecoration decorations;
    @Autowired LivePresentation presentations;
    @Autowired(required=false) LiveAgreements agreements;
    @Autowired(required=false) PhoneVerification phones;
    @Autowired(required=false) LiveDirectory directory;
    private LiveDirectory directory(){if(directory==null){directory=new LiveDirectory();directory.db=db;}return directory;}

    public boolean enabled() {return enabled;}
    public boolean mediaReady() {return media.ready();}
    public Map<String,Object> capabilities() {return map("enabled",enabled,"mediaReady",mediaReady(),"termsVersion",TERMS_VERSION);}
    public void available() {require(enabled,"直播功能尚未开放");}
    public Map<String,Object> settings(){available();return db.one("SELECT s.*,COALESCE(g.free_daily_limit,1) free_daily_limit,COALESCE(g.free_seconds,60) free_seconds,COALESCE(g.ranking_enabled,1) ranking_enabled FROM live_settings s LEFT JOIN live_global_option g ON g.id=1 WHERE s.id=1");}
    boolean business(Map<String,Object> r,String key){return yes(r.get(key))&&yes(settings().get(key));}
    boolean rankingEnabled(){return yes(settings().get("ranking_enabled"));}
    boolean adult(long uid){return db.count("SELECT COUNT(*) FROM live_verification v JOIN live_age_check a ON a.user_id=v.user_id WHERE v.user_id=? AND v.status='approved' AND a.adult=1",uid)>0;}
    @Transactional(rollbackFor=Exception.class)
    public void saveSettings(Map<String,Object>b,String operator){
        available();Map<String,Object> before=settings();
        db.update("UPDATE live_settings SET free_enabled=?,paid_enabled=?,gifts_enabled=?,cohost_enabled=? WHERE id=1",yes(b.get("free_enabled")),yes(b.get("paid_enabled")),yes(b.get("gifts_enabled")),yes(b.get("cohost_enabled")));
        // Clients that only send the four switches keep the defaults they do not show.
        int limit=integer(b.getOrDefault("free_daily_limit",before.get("free_daily_limit")),0,20),seconds=integer(b.getOrDefault("free_seconds",before.get("free_seconds")),1,999999);
        boolean ranking=b.containsKey("ranking_enabled")?yes(b.get("ranking_enabled")):yes(before.get("ranking_enabled"));
        db.update("INSERT INTO live_global_option(id,free_daily_limit,free_seconds,ranking_enabled) VALUES(1,?,?,?) ON DUPLICATE KEY UPDATE free_daily_limit=VALUES(free_daily_limit),free_seconds=VALUES(free_seconds),ranking_enabled=VALUES(ranking_enabled),updated_at=CURRENT_TIMESTAMP(3)",limit,seconds,ranking);
        // New sessions start from these defaults; existing ones change only when the operator asks.
        if(yes(b.get("apply_to_rooms"))){
            db.update("UPDATE live_room SET free_daily_limit=?,free_seconds=? WHERE status<>'ended'",limit,seconds);
            db.update("INSERT INTO live_room_appraisal_timing(room_id,revision) SELECT id,1 FROM live_room WHERE status<>'ended' ON DUPLICATE KEY UPDATE revision=revision+1,updated_at=CURRENT_TIMESTAMP(3)");
        }
        db.update("UPDATE live_room SET version=version+1 WHERE status IN ('preview','live')");audit(0,operator,"global_settings",0L,settings(),"");
    }
    @Transactional(rollbackFor=Exception.class)
    public void keyword(Map<String,Object> b,String operator){
        available();String word=text(b.get("word"),50,true);boolean remove=yes(b.get("remove"));
        int changed=remove?db.update("DELETE FROM live_keyword WHERE word=?",word):db.update("INSERT IGNORE INTO live_keyword(word) VALUES(?)",word);
        if(changed>0)audit(0,operator,remove?"remove_keyword":"add_keyword",0L,map("word",word),"");
    }
    long user(String token) {Map<String,Object> u=app.requireUser(token);require(!"0".equals(String.valueOf(u.get("status"))),"账号已停用");return id(u.get("userId"));}
    public String viewerIdentity(String token,String visitor) {
        Map<String,Object> u=app.optionalUser(token);if(u!=null)return "member:"+id(u.get("userId"));
        require(visitor!=null&&visitor.matches("[a-fA-F0-9-]{36}"),"访客编号无效");return "visitor:"+visitor;
    }
    public Map<String,Object> room(long id,boolean lock) {
        available();Map<String,Object> r=db.one("SELECT r.*, (SELECT s.owner_user_id FROM live_room_store_owner s WHERE s.room_id=r.id) storeOwnerUserId FROM live_room r WHERE r.id=?"+(lock?" FOR UPDATE":""),id);
        require(r!=null,"直播间不存在");r.put("officialShop",db.count("SELECT COUNT(*) FROM live_official_room WHERE room_id=?",id)>0);directory().decorate(r);return r;
    }
    void host(Map<String,Object> r,Long user,boolean admin) {require(admin||(user!=null&&user==id(r.get("host_user_id"))),"仅本场主播或运营人员可操作");}
    void allowed(long room,long uid,String action) {
        Map<String,Object> r=db.one("SELECT MAX(blocked) blocked,MAX(muted) muted,MAX(cohost_banned) cohost_banned FROM live_restriction WHERE user_id=? AND room_id IN (0,?)",uid,room);
        require(!yes(r.get("blocked")),"您已被限制参与该直播间");
        if("chat".equals(action))require(!yes(r.get("muted")),"您当前被禁言");
        if("cohost".equals(action))require(!yes(r.get("cohost_banned")),"连麦权限已被限制");
    }
    void active(Map<String,Object> r,String mode) {require("live".equals(r.get("status")),"本场尚未开始或已结束");if(mode!=null)require(mode.equals(r.get("mode")),"当前不是该业务场次");}
    static boolean genericCohost(Map<String,Object> e){return e.get("product_snapshot")!=null&&yes(JSON.parseObject(e.get("product_snapshot").toString()).get("genericCohost"));}
    long freeUsed(long uid) {
        java.time.LocalDate day=java.time.Instant.ofEpochMilli(db.now()).atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate();
        Timestamp from=Timestamp.from(day.atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant());
        Timestamp until=Timestamp.from(day.plusDays(1).atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant());
        return db.count("SELECT COUNT(*) FROM live_entry WHERE user_id=? AND kind='free' AND (product_snapshot IS NULL OR JSON_EXTRACT(product_snapshot,'$.genericCohost') IS NULL) AND connected_at>=? AND connected_at<?",uid,from,until);
    }
    public List<Map<String,Object>> rooms(boolean admin) {return rooms(admin,"","");}
    public List<Map<String,Object>> rooms(boolean admin,String category,String keyword) {
        if(!enabled)return Collections.emptyList();return directory().rooms(admin,category,keyword);
    }
    public List<Map<String,Object>> officialRooms() {
        if(!enabled)return Collections.emptyList();
        return db.list("SELECT r.id,r.title,r.title_en,r.mode,r.status,r.cover,"+LiveShop.publicCount("r")+" shopCount FROM live_room r JOIN live_official_room b ON b.room_id=r.id JOIN auc_platform_shop p ON p.shop_id=1 AND p.merchant_id=b.merchant_id JOIN auc_merchant m ON m.merchant_id=p.merchant_id AND m.user_id=p.user_id AND m.status='approved' WHERE "+LiveShop.publicRooms("r")+" ORDER BY CASE r.status WHEN 'live' THEN 0 WHEN 'preview' THEN 1 ELSE 2 END,r.id DESC LIMIT 100");
    }
    public List<Map<String,Object>> storeRooms(long merchantId) {
        require(merchantId>0,"店铺编号无效");if(!enabled)return Collections.emptyList();
        return db.list("SELECT r.id,r.title,r.title_en,r.mode,r.status,r.cover,"+LiveShop.publicCount("r")+" shopCount FROM live_room r JOIN auc_merchant m ON m.merchant_id=? AND m.status='approved' LEFT JOIN live_official_room b ON b.room_id=r.id LEFT JOIN auc_platform_shop p ON p.shop_id=1 AND p.merchant_id=b.merchant_id AND p.user_id=m.user_id WHERE ((b.room_id IS NULL AND COALESCE((SELECT s.owner_user_id FROM live_room_store_owner s WHERE s.room_id=r.id),r.host_user_id)=m.user_id) OR (b.merchant_id=m.merchant_id AND p.merchant_id IS NOT NULL)) AND "+LiveShop.publicRooms("r")+" ORDER BY CASE r.status WHEN 'live' THEN 0 WHEN 'preview' THEN 1 ELSE 2 END,r.id DESC LIMIT 100",merchantId);
    }
    private static final String QUEUE_SQL="SELECT e.id,e.kind,e.priority,e.pinned,e.status,e.user_id,e.duration_seconds,e.host_muted,e.invited_at,e.connected_at,UNIX_TIMESTAMP(e.connected_at)*1000 connected_at_ms,CONCAT(LEFT(u.nickname,1),'***') nickname,CASE WHEN e.status='waiting' THEN ROW_NUMBER() OVER(PARTITION BY e.status ORDER BY e.pinned DESC,e.priority DESC,e.created_at,e.id) END position FROM live_entry e JOIN auc_user u ON u.user_id=e.user_id WHERE e.room_id=? AND e.kind IN ('free','paid') AND e.status IN ('waiting','invited','connected')";
    private List<Map<String,Object>> queueRows(long rid,boolean manager,String kind,int limit,int offset) {
        List<Map<String,Object>> rows=db.list("SELECT q.*"+(manager?",COALESCE(x.blocked,0) blocked,COALESCE(x.muted,0) muted,COALESCE(x.cohost_banned,0) cohost_banned":"")+" FROM ("+QUEUE_SQL+") q LEFT JOIN live_restriction x ON x.room_id=? AND x.user_id=q.user_id WHERE (?='' OR q.kind=?) ORDER BY CASE WHEN q.status='waiting' THEN 1 ELSE 0 END,q.position,q.id LIMIT ? OFFSET ?",rid,rid,kind,kind,limit,offset);
        if(!manager)rows.forEach(row->row.remove("user_id"));
        long now=db.now();rows.forEach(row->calls.decorate(row,now));
        return rows;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> queuePage(long rid,String token,boolean admin,String kind,int page) {
        Map<String,Object> r=room(rid,false);Map<String,Object> u=app.optionalUser(token);Long uid=u==null?null:id(u.get("userId"));
        boolean manager=admin||(uid!=null&&uid==id(r.get("host_user_id")));
        require(manager||!"draft".equals(r.get("status")),"本场尚未公开");if(uid!=null)allowed(rid,uid,"view");
        require(Arrays.asList("","free","paid").contains(kind),"排队类型无效");require(page>=1&&page<=100000,"页码无效");
        long total=db.count("SELECT COUNT(*) FROM live_entry WHERE room_id=? AND kind IN ('free','paid') AND status IN ('waiting','invited','connected') AND (?='' OR kind=?)",rid,kind,kind);
        return map("rows",queueRows(rid,manager,kind,20,(page-1)*20),"total",total,"pageNum",page,"pageSize",20);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> hostRestrictions(long rid,String token,int page) {
        host(room(rid,false),user(token),false);require(page>=1&&page<=100000,"页码无效");
        String where=" FROM live_restriction x JOIN auc_user u ON u.user_id=x.user_id WHERE x.room_id=? AND (x.blocked=1 OR x.muted=1 OR x.cohost_banned=1)";
        return map("total",db.count("SELECT COUNT(*)"+where,rid),"rows",db.list("SELECT x.user_id,x.blocked,x.muted,x.cohost_banned,x.reason,CONCAT(LEFT(u.nickname,1),'***') nickname"+where+" ORDER BY x.user_id LIMIT 20 OFFSET ?",rid,(page-1)*20),"pageNum",page);
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> followHost(long rid,String token,boolean active) {
        long viewer=user(token);
        Map<String,Object> room=room(rid,true);
        require(!Arrays.asList("draft","cancelled").contains(room.get("status")),"本场尚未公开或已归档");
        allowed(rid,viewer,"view");
        long host=id(room.get("host_user_id"));
        require(viewer!=host,"不能关注自己");
        if(active)orders.toggleFollowInsert(viewer,"user",host);
        else orders.toggleFollowDelete(viewer,"user",host);
        return map("active",active);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> view(long rid,String token,boolean admin) {
        return view(rid,token,admin,null);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> view(long rid,String token,boolean admin,Long requestedAuction) {
        Map<String,Object> r=room(rid,false);Map<String,Object> u=app.optionalUser(token);Long uid=u==null?null:id(u.get("userId"));
        boolean manager=admin||(uid!=null&&uid==id(r.get("host_user_id")));
        require(manager||!Arrays.asList("draft","cancelled").contains(r.get("status")),"本场尚未公开或已归档");
        if(uid!=null)allowed(rid,uid,"view");
        Map<String,Object> out=map("room",r,"serverNow",db.now(),"manager",manager,"mediaReady",mediaReady(),"termsVersion",TERMS_VERSION);
        out.put("followingHost",!manager && uid!=null && orders.countFollow(uid,"user",id(r.get("host_user_id")))>0);
        out.put("decoration",decorations.read(rid));
        out.put("presentation",presentations.read(rid));
        out.put("shopItem",LiveShop.preview(db,r));
        out.put("shopAvailable",(manager && !yes(r.get("officialShop"))) || LiveShop.available(db,r));
        long shopCount=LiveShop.count(db,r);out.put("shopCount",shopCount);r.put("shopCount",shopCount);
        out.put("giftBagReady",LiveGiftBag.ready(db));
        if(agreements!=null){Map<String,Object> terms=agreements.bundle();out.put("termsVersion",terms.get("version"));out.put("termsReady",terms.get("ready"));}
        Map<String,Object> schedule=db.one("SELECT UNIX_TIMESTAMP(planned_at)*1000 planned_ms FROM live_schedule WHERE room_id=?",rid);
        r.put("planned_ms",schedule==null?null:schedule.get("planned_ms"));
        Map<String,Object> global=settings(),effective=new HashMap<>();
        for(String key:Arrays.asList("free_enabled","paid_enabled","gifts_enabled","cohost_enabled"))effective.put(key,yes(r.get(key))&&yes(global.get(key)));
        out.put("business",effective);
        Map<String,Object> timing=appraisalTiming(r);out.put("appraisalTiming",timing);
        List<Map<String,Object>> products=db.list("SELECT p.*,COALESCE(x.animation_url,'') animation_url FROM live_product p LEFT JOIN live_product_extra x ON x.product_id=p.id WHERE enabled=1 AND COALESCE(x.archived,0)=0 AND (room_id IS NULL OR room_id=?) ORDER BY kind,sort_order,id",rid);
        if(timing.get("paid_seconds")!=null)products.stream().filter(p->"tier".equals(p.get("kind"))).forEach(p->p.put("duration_seconds",timing.get("paid_seconds")));
        if(!"appraisal".equals(r.get("mode")))products.removeIf(p->"tier".equals(p.get("kind")));
        out.put("products",products);
        out.put("queue",queueRows(rid,manager,"",20,0));
        out.put("queueCounts",db.one("SELECT COUNT(*) total,COALESCE(SUM(kind='free'),0) free,COALESCE(SUM(kind='paid'),0) paid,COALESCE(SUM(status='waiting'),0) waiting FROM live_entry WHERE room_id=? AND kind IN ('free','paid') AND status IN ('waiting','invited','connected')",rid));
        // The ranking can be switched off platform-wide; an L6 gift pins its sender above the point order.
        boolean ranking=yes(global.get("ranking_enabled"));out.put("rankingEnabled",ranking);
        out.put("ranking",!ranking?Collections.emptyList():LiveGiftMembership.badgeRanks(db.list("SELECT CONCAT(LEFT(u.nickname,1),'***') nickname,SUM(e.points) points,MAX(e.kind='gift' AND e.priority=6) pinned,"+LiveGiftMembership.RANK_SCORE+" FROM live_entry e JOIN auc_user u ON u.user_id=e.user_id WHERE e.room_id=? AND e.ranked=1 AND e.status IN ('connected','completed') GROUP BY e.room_id,e.user_id,u.nickname ORDER BY pinned DESC,points DESC,MIN(e.id) LIMIT 10",rid)));
        List<Map<String,Object>> links=LiveCatalogue.storeAuctionLinks(db,r);
        List<Map<String,Object>> lots=db.list("SELECT l.auction_id,a.status,a.current_price,a.start_price,a.bid_increment,a.deposit_amount,UNIX_TIMESTAMP(a.end_time)*1000 ends_at,g.title,g.cover_image,x.title_en,x.description_en,UNIX_TIMESTAMP(x.planned_at)*1000 planned_ms,COALESCE(x.duration_seconds,120) duration_seconds,COALESCE(v.active,0) reserved FROM live_lot l JOIN auc_auction a ON a.auction_id=l.auction_id JOIN auc_goods g ON g.goods_id=a.goods_id LEFT JOIN live_lot_detail x ON x.auction_id=a.auction_id LEFT JOIN live_reservation v ON v.auction_id=a.auction_id AND v.user_id=? WHERE l.room_id=? "+(manager?"":"AND g.storefront_hidden=0 ")+"ORDER BY l.sort_order,l.auction_id",uid,rid);
        out.put("storeAuctionLinks",links);
        out.put("lots",lots);
        Long active=r.get("active_auction_id")==null?null:id(r.get("active_auction_id"));
        Map<String,Object> nativeLot=lots.stream().filter(l->Objects.equals(id(l.get("auction_id")),requestedAuction!=null?requestedAuction:active)).findFirst().orElse(null);
        boolean showStoreLot=!admin && (requestedAuction!=null || "auction".equals(r.get("mode"))) &&
                (nativeLot==null || requestedAuction==null && Arrays.asList("failed","success","cancelled").contains(nativeLot.get("status")));
        Map<String,Object> storeLot=showStoreLot?links.stream().filter(l->requestedAuction==null || id(l.get("auction_id"))==requestedAuction.longValue()).findFirst().orElse(null):null;
        if(showStoreLot && requestedAuction!=null && storeLot==null)storeLot=LiveCatalogue.finishedStoreLot(db,rid,requestedAuction);
        Map<String,Object> selected=storeLot!=null?storeLot:nativeLot;
        Map<String,Object> a=selected==null?null:app.visibleAuctionForViewer(id(selected.get("auction_id")),token);
        if(a!=null) {
            a.put("storeLinked",storeLot!=null);
            a.put("nativeLive",LiveAuctionGuard.isLive(a));
            a.put("currentPrice",a.get("price"));a.put("bidIncrement",a.get("step"));a.put("depositAmount",a.get("deposit"));
            Map<String,Object> detail=db.one("SELECT title_en,description_en FROM live_lot_detail WHERE auction_id=?",a.get("auctionId"));if(detail!=null)a.putAll(detail);
            if("paused".equals(a.get("status"))){
                Map<String,Object> lot=db.one("SELECT paused_seconds FROM live_lot WHERE room_id=? AND auction_id=?",rid,a.get("auctionId"));
                if(lot!=null)a.put("pausedSeconds",lot.get("paused_seconds"));
            }
            a.put("paymentHours",TradeTerms.read(a.get("ruleSnapshot")).getOrDefault("paymentHours",48));
            out.put("auction",a);
        } else if(!manager && requestedAuction==null) r.put("active_auction_id",null);
        if(uid!=null) {
            BigDecimal giftPoints=LiveGiftMembership.points(db,rid,uid);
            out.put("myGiftMembership",map("points",giftPoints,"level",LiveGiftMembership.level(giftPoints),"thresholds",LiveGiftMembership.THRESHOLDS));
            out.put("mine",db.list("SELECT * FROM live_entry WHERE room_id=? AND user_id=? ORDER BY id DESC LIMIT 30",rid,uid));
            Map<String,Object> current=db.one("SELECT * FROM live_entry WHERE room_id=? AND user_id=? AND kind IN ('free','paid') AND status IN ('waiting','invited','connected','pending_payment','refunding') ORDER BY CASE WHEN status='refunding' THEN 1 ELSE 0 END,id DESC LIMIT 1",rid,uid);
            if(current!=null&&"waiting".equals(current.get("status")))current.put("position",db.one("SELECT q.position FROM ("+QUEUE_SQL+") q WHERE q.id=?",rid,current.get("id")).get("position"));
            // An invitation lapses after 30 seconds, or earlier at the paid request's refund deadline.
            if(current!=null&&"invited".equals(current.get("status")))current.put("invite_expires_ms",Math.min(epoch(current.get("invited_at"))+30000,current.get("refund_due")==null?Long.MAX_VALUE:epoch(current.get("refund_due"))));
            out.put("currentEntry",current);
            calls.decorate(current,db.now());
            out.put("verified",db.count("SELECT COUNT(*) FROM live_verification WHERE user_id=? AND status='approved'",uid)>0);
            out.put("adult",adult(uid));
        }
        if(manager) {
            out.put("modeSwitchAuctionActive","live".equals(r.get("status")) && !"appraisal".equals(r.get("mode")) && modeSwitchAuctionActive(r));
            out.put("incomeSettlement",db.one("SELECT COALESCE(SUM(s.gross_amount),0) gross,COALESCE(SUM(s.commission_amount),0) commission,COALESCE(SUM(s.net_amount),0) net FROM auc_order_settlement s JOIN live_entry e ON e.order_id=s.order_id WHERE e.room_id=? AND s.status='settled'",rid));
            out.put("income",db.one("SELECT COALESCE(SUM(CASE WHEN status='completed' THEN amount ELSE 0 END),0) earned,COALESCE(SUM(CASE WHEN status IN ('waiting','invited') THEN amount ELSE 0 END),0) waiting,COALESCE(SUM(CASE WHEN status='refunded' THEN amount ELSE 0 END),0) refunded,COALESCE(SUM(COALESCE((SELECT c.served_ms/1000 FROM live_call_clock c WHERE c.entry_id=live_entry.id),TIMESTAMPDIFF(SECOND,connected_at,ended_at))),0) seconds FROM live_entry WHERE room_id=?",rid));
            out.put("incomeByKind",db.list("SELECT kind,COUNT(*) completed_count,COALESCE(SUM(amount),0) earned,COALESCE(SUM(COALESCE((SELECT c.served_ms/1000 FROM live_call_clock c WHERE c.entry_id=live_entry.id),TIMESTAMPDIFF(SECOND,connected_at,ended_at))),0) seconds FROM live_entry WHERE room_id=? AND status='completed' GROUP BY kind",rid));
            out.put("entries",db.list("SELECT * FROM live_entry WHERE room_id=? ORDER BY id DESC LIMIT 200",rid));
        }
        // Operational IDs and financial totals are never part of public broadcasts.
        if(!manager){r.remove("host_user_id");r.remove("storeOwnerUserId");}return out;
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> saveRoom(Long rid,Map<String,Object> b,String operator) {
        available();String title=text(b.get("title"),100,true),en=text(b.get("title_en"),160,true);
        long host=id(b.get("host_user_id"));require(db.count("SELECT COUNT(*) FROM auc_user WHERE user_id=? AND status=1",host)==1,"主播账号不存在或已停用");
        String mode=text(b.getOrDefault("mode","auction"),16,true);require(LiveDirectory.MODES.contains(mode),"场次类型无效");
        // A field left out keeps the session's value, or the platform default for a new session.
        Map<String,Object> base=rid==null?settings():room(rid,true);
        String cover=asset(b.get("cover"));int limit=integer(b.getOrDefault("free_daily_limit",base.get("free_daily_limit")),0,20),seconds=integer(b.getOrDefault("free_seconds",base.get("free_seconds")),1,999999);
        boolean official=rid==null?yes(b.get("officialShop")):yes(base.get("officialShop"));
        require(rid==null||!b.containsKey("officialShop")||yes(b.get("officialShop"))==official,"场次店铺绑定不可修改，请新建场次");
        Object boundOwner = base.get("storeOwnerUserId");
        Long owner = boundOwner == null ? null : id(boundOwner);
        Object requestedOwner = b.get("storeOwnerUserId");
        if (rid == null && !official && requestedOwner != null) owner = id(requestedOwner);
        if (rid != null && requestedOwner != null)
            require(!official && id(requestedOwner) == (owner == null ? id(base.get("host_user_id")) : owner.longValue()), "场次所属店铺不可更换");
        boolean changedHost = rid != null && host != id(base.get("host_user_id"));
        if (!official && owner == null && changedHost &&
                db.count("SELECT COUNT(*) FROM auc_merchant WHERE user_id=? AND status='approved'",base.get("host_user_id")) > 0)
            owner = id(base.get("host_user_id"));
        if (owner != null && boundOwner == null)
            require(db.count("SELECT COUNT(*) FROM auc_merchant WHERE user_id=? AND status='approved'",owner)==1,"店主须有已审核的店铺");
        if ((rid == null || changedHost) && (official || owner != null && host != owner.longValue() || changedHost))
            require(db.count("SELECT COUNT(*) FROM live_verification WHERE user_id=? AND status='approved'",host)==1,"请先完成受邀主播实名认证");
        Long officialMerchant=null;
        if(rid==null&&official){
            Map<String,Object> platform=orders.selectPlatformShop();
            require(platform!=null&&"approved".equals(platform.get("status")),"请先完成官方店铺设置");
            officialMerchant=id(platform.get("merchantId"));
        }
        if(rid==null){
            rid=db.insert("INSERT INTO live_room(title,title_en,host_user_id,mode,cover,free_daily_limit,free_seconds) VALUES(?,?,?,?,?,?,?)",title,en,host,mode,cover,limit,seconds);
            if(official)db.update("INSERT INTO live_official_room(room_id,merchant_id,created_by) VALUES(?,?,?)",rid,officialMerchant,text(operator,64,true));
        }
        else {Map<String,Object> r=room(rid,true);require(!Arrays.asList("ended","cancelled").contains(r.get("status")),"已结束或归档场次不可修改");require(!"live".equals(r.get("status"))||host==id(r.get("host_user_id")),"直播中不可更换主播");
            require(mode.equals(r.get("mode")),"请使用切换场次操作调整直播类型");
            db.update("UPDATE live_room SET title=?,title_en=?,host_user_id=?,cover=?,free_daily_limit=?,free_seconds=?,version=version+1 WHERE id=?",title,en,host,cover,limit,seconds,rid);}
        if (owner != null && boundOwner == null)
            db.update("INSERT INTO live_room_store_owner(room_id,owner_user_id) VALUES(?,?)",rid,owner);
        directory().assign(rid,mode,b,base);
        if(!String.valueOf(seconds).equals(String.valueOf(base.get("free_seconds"))))bumpTiming(rid);
        audit(rid,operator,"save_room",rid,map("title",title,"officialShop",official),"");return room(rid,false);
    }
    Map<String,Object> appraisalTiming(Map<String,Object> r){
        Map<String,Object> t=db.one("SELECT paid_seconds,revision FROM live_room_appraisal_timing WHERE room_id=?",r.get("id"));
        return map("free_seconds",r.get("free_seconds"),"paid_seconds",t==null?null:t.get("paid_seconds"),"revision",t==null?0L:t.get("revision"));
    }
    private void bumpTiming(long rid){db.update("INSERT INTO live_room_appraisal_timing(room_id,revision) VALUES(?,1) ON DUPLICATE KEY UPDATE revision=revision+1,updated_at=CURRENT_TIMESTAMP(3)",rid);}
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> saveAppraisalTiming(long rid,String token,Map<String,Object> b){
        Map<String,Object> r=room(rid,true);long uid=user(token);host(r,uid,false);allowed(rid,uid,"view");
        require(!Arrays.asList("ended","cancelled").contains(r.get("status")),"已结束场次不可修改");
        require("appraisal".equals(r.get("mode")),"当前不是鉴宝场次");
        Map<String,Object> before=appraisalTiming(r);
        require(String.valueOf(before.get("revision")).equals(String.valueOf(b.get("revision"))),"本场时长已更新，请重新读取后调整");
        int free=integer(b.get("free_seconds"),1,999999);
        require(b.containsKey("paid_seconds"),"请选择付费默认时长或沿用套餐时长");
        Integer paid=b.get("paid_seconds")==null?null:integer(b.get("paid_seconds"),1,999999);
        db.update("UPDATE live_room SET free_seconds=? WHERE id=?",free,rid);
        db.update("INSERT INTO live_room_appraisal_timing(room_id,paid_seconds,revision) VALUES(?,?,1) ON DUPLICATE KEY UPDATE paid_seconds=VALUES(paid_seconds),revision=revision+1,updated_at=CURRENT_TIMESTAMP(3)",rid,paid);
        Map<String,Object> after=appraisalTiming(room(rid,false));
        audit(rid,"user:"+uid,"appraisal_timing",rid,map("before",before,"after",after),"");
        event(rid,"queue",map("timingChanged",true),null);return after;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Map<String,Object> control(long rid,String token,boolean admin,String operator,Map<String,Object> b) {
        String action=text(b.get("action"),30,true);
        // Ending settles unstarted lots: lock their auctions before the room, the order bids and deposits use.
        if("end".equals(action))db.list("SELECT a.auction_id FROM auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id WHERE l.room_id=? AND a.status='preview' ORDER BY a.auction_id FOR UPDATE",rid);
        // A bid can extend a mounted store auction on its last second. READ_COMMITTED sees that new deadline
        // after a lock wait. Both paths take the auction locks before the room.
        if("switch".equals(action))db.list("SELECT a.auction_id FROM live_room_auction_link k JOIN auc_auction a ON a.auction_id=k.auction_id WHERE k.room_id=? AND a.status IN ('preview','running','paused') ORDER BY k.auction_id FOR UPDATE OF a",rid);
        Map<String,Object> r=room(rid,true);host(r,admin?null:user(token),admin);
        if(!admin)operator="user:"+user(token);
        require(admin||!Arrays.asList("restart","archive").contains(action),"仅后台管理员可重新开放或归档直播间");
        require(admin||!"appraisal".equals(r.get("mode"))||!Arrays.asList("end","switch").contains(action),"鉴宝直播间为固定专家岗位；如需结束直播请联系后台管理员");
        require(!"cancelled".equals(r.get("status")),"直播间已归档，仅保留历史记录");
        long now=db.now();
        if("hide_plaza".equals(action)||"show_plaza".equals(action)){
            require(admin,"仅后台管理员可修改广场展示");
            if("hide_plaza".equals(action)) db.update("INSERT IGNORE INTO live_plaza_hidden(room_id) VALUES(?)",rid);
            else db.update("DELETE FROM live_plaza_hidden WHERE room_id=?",rid);
        }
        else if("preview".equals(action)){require("draft".equals(r.get("status")),"仅草稿可预告");db.update("UPDATE live_room SET status='preview' WHERE id=?",rid);}
        else if("start".equals(action)){require(mediaReady(),"请先完成音视频服务配置与联调");require(Arrays.asList("draft","preview").contains(r.get("status")),"场次状态不支持开播");db.update("UPDATE live_room SET status='live',started_at=CURRENT_TIMESTAMP(3) WHERE id=?",rid);}
        else if("restart".equals(action)){
            require("appraisal".equals(r.get("mode"))&&"ended".equals(r.get("status")),"仅已结束的固定鉴宝直播间可重新开放");
            require(r.get("active_entry_id")==null,"请先处理当前连麦");
            db.update("UPDATE live_room SET status='preview',started_at=NULL,ended_at=NULL,active_auction_id=NULL,version=version+1 WHERE id=?",rid);
            db.update("DELETE FROM live_schedule WHERE room_id=?",rid);
        } else if("archive".equals(action)){
            require(Arrays.asList("draft","preview","ended").contains(r.get("status")),"请先结束直播，再删除并归档");
            requireArchiveReady(rid,r);
            // Keep the room ID, profile, reports and accounting references. Public lists only expose preview/live rooms.
            db.update("UPDATE live_room SET status='cancelled',active_entry_id=NULL,active_auction_id=NULL,version=version+1 WHERE id=?",rid);
            revoke(rid,"host_"+rid,3700);
        }
        else if("switch".equals(action)){
            active(r,null);
            String mode=text(admin?b.getOrDefault("mode","auction".equals(r.get("mode"))?"shop":"auction"):b.get("mode"),16,true);
            require(LiveDirectory.MODES.contains(mode),"场次类型无效");
            if(!admin)require(Arrays.asList("shop","auction").contains(mode),"请选择竞拍或直购模式");
            if(mode.equals(r.get("mode"))){
                if(admin){directory().assign(rid,mode,b,r);event(rid,"state",map("changed",true),null);}
                return room(rid,false);
            }
            require(!"appraisal".equals(r.get("mode")) && Arrays.asList("shop","auction").contains(mode),
                    "鉴宝为固定岗位，其他类别仅可切换到竞拍或卖货");
            require(!b.containsKey("expectedMode")||Objects.equals(b.get("expectedMode"),r.get("mode")),"直播间模式已更新，请刷新后重新选择");
            Map<String,Object> current=r.get("active_entry_id")==null?null:db.one("SELECT status FROM live_entry WHERE id=?",r.get("active_entry_id"));
            require(current==null||!"connected".equals(current.get("status")),"请先结束当前连麦");
            require(!modeSwitchAuctionActive(r),"有拍品正在竞拍或已暂停，请在竞拍结束后切换");
            List<Map<String,Object>> queued=queued(rid);
            require(queued.isEmpty()||(admin&&yes(b.get("clearQueue"))),"请先处理排队或等待接通的连麦申请，再切换模式");
            for(Map<String,Object> e:queued)cancelEntry(e,"主播切换专场，未接通的申请已取消");
            db.update("UPDATE live_room SET mode=?,active_auction_id=NULL WHERE id=?",mode,rid);
            directory().assign(rid,mode,admin?b:Collections.emptyMap(),map("recommended",r.get("recommended")));
        } else if("clear_queue".equals(action)) {
            active(r,null);for(Map<String,Object> e:queued(rid))cancelEntry(e,"主播清空排队，未接通的申请已取消");
        } else if("end".equals(action)) {
            active(r,null);require(db.count("SELECT COUNT(*) FROM auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id WHERE l.room_id=? AND a.status IN ('running','paused')",rid)==0,"请先落槌或流拍后结束直播");
            if(r.get("active_entry_id")!=null)finish(rid,id(r.get("active_entry_id")),now);
            db.update("UPDATE live_room SET status='ended',ended_at=CURRENT_TIMESTAMP(3),active_entry_id=NULL WHERE id=?",rid);
            revoke(rid,"host_"+rid,3700);
            for(Map<String,Object> e:db.list("SELECT * FROM live_entry WHERE room_id=? AND status IN ('waiting','invited') FOR UPDATE",rid))cancelEntry(e,"直播结束前未接通");
            // A lot can only start in its own live room, so unstarted lots are unsold and their deposits are released now.
            for(Map<String,Object> lot:db.list("SELECT a.auction_id FROM auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id WHERE l.room_id=? AND a.status='preview' ORDER BY a.auction_id FOR UPDATE",rid)) {
                long aid=id(lot.get("auction_id"));
                db.update("UPDATE auc_auction SET status='failed',version=version+1 WHERE auction_id=?",aid);DepositSettlement.cancelAuction(orders,aid);
                LiveCatalogue.notifyLot(db,rid,aid,"unsold","unsold");audit(rid,operator,"fail",aid,map("reason","session_ended"),"");
            }
        } else if("settings".equals(action)) {
            db.update("UPDATE live_room SET free_enabled=?,paid_enabled=?,gifts_enabled=?,cohost_enabled=? WHERE id=?",yes(b.get("free_enabled")),yes(b.get("paid_enabled")),yes(b.get("gifts_enabled")),yes(b.get("cohost_enabled")),rid);
        } else if("announce".equals(action)) {
            db.update("UPDATE live_room SET announcement=?,announcement_en=? WHERE id=?",text(b.get("announcement"),500,false),text(b.get("announcement_en"),700,false),rid);
        } else throw new ServiceException("不支持的场次操作");
        if("start".equals(action)||"end".equals(action))LiveShowcase.notifyRoom(db,rid,"start".equals(action)?"session_started":"session_ended",action);
        audit(rid,operator,action,rid,Collections.emptyMap(),"");event(rid,"state",map("action",action),null);return room(rid,false);
    }

    private boolean modeSwitchAuctionActive(Map<String,Object> room) {
        if(db.count("SELECT COUNT(*) FROM live_lot l JOIN auc_auction a ON a.auction_id=l.auction_id WHERE l.room_id=? AND (a.status='paused' OR (a.status='running' AND a.end_time>NOW()))",room.get("id"))>0)return true;
        return "auction".equals(room.get("mode")) && LiveCatalogue.hasOngoingStoreAuction(db,room);
    }
    private void requireArchiveReady(long rid,Map<String,Object> r) {
        require(r.get("active_entry_id")==null&&db.count("SELECT COUNT(*) FROM live_entry WHERE room_id=? AND status NOT IN ('completed','cancelled','refunded')",rid)==0,"还有未完成或待退款的鉴宝／礼物申请，请处理后再归档");
        require(db.count("SELECT COUNT(*) FROM auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id WHERE l.room_id=? AND a.status IN ('preview','running','paused')",rid)==0,"还有未结束的拍品，请先完成或流拍");
        require(db.count("SELECT COUNT(*) FROM live_refund f JOIN live_entry e ON e.id=f.entry_id WHERE e.room_id=? AND f.status<>'completed'",rid)==0,"还有未完成的退款，请处理后再归档");
        require(db.count("SELECT COUNT(*) FROM live_deposit_order d JOIN live_lot l ON l.auction_id=d.auction_id WHERE l.room_id=? AND d.status NOT IN ('applied','forfeited','refunded','closed')",rid)==0,"还有保证金待处理，请结算后再归档");
        require(db.count("SELECT COUNT(*) FROM auc_deposit d JOIN live_lot l ON l.auction_id=d.auction_id WHERE l.room_id=? AND d.status IN ('frozen','review')",rid)==0,"还有冻结或待核对的保证金，请结算后再归档");
        require(db.count("SELECT COUNT(*) FROM auc_order o LEFT JOIN auc_order_settlement s ON s.order_id=o.order_id WHERE (EXISTS(SELECT 1 FROM live_entry e WHERE e.order_id=o.order_id AND e.room_id=?) OR EXISTS(SELECT 1 FROM live_shop_order x WHERE x.order_id=o.order_id AND x.room_id=?) OR EXISTS(SELECT 1 FROM live_lot l WHERE l.auction_id=o.auction_id AND l.room_id=?)) AND (o.status NOT IN ('completed','received','cancelled','refunded') OR s.status='pending')",rid,rid,rid)==0,"还有未完成或未结算的订单，请处理后再归档");
    }
    public List<Map<String,Object>> products() {return products(false);}
    public List<Map<String,Object>> products(boolean archived) {available();return db.list("SELECT p.*,COALESCE(x.animation_url,'') animation_url,COALESCE(x.archived,0) archived FROM live_product p LEFT JOIN live_product_extra x ON x.product_id=p.id WHERE COALESCE(x.archived,0)=? ORDER BY kind,sort_order,id",archived);}
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> saveProduct(Long pid,Map<String,Object> b,String operator) {
        available();String kind=text(b.get("kind"),16,true);require(Arrays.asList("tier","gift").contains(kind),"类型无效");
        String name=text(b.get("name"),80,true),en=text(b.get("name_en"),120,true);BigDecimal price=money(b.get("price"));
        int priority=integer(b.getOrDefault("priority",1),1,"tier".equals(kind)?3:6),duration=integer(b.getOrDefault("duration_seconds",60),1,999999);
        String effect=text(b.getOrDefault("effect","static"),20,true);require(Arrays.asList("static","float","popup","fullscreen","banner","pinned","chat_only").contains(effect),"礼物效果类型无效");
        boolean chatOnly="chat_only".equals(effect);
        require(!chatOnly || "gift".equals(kind),"公屏图标仅适用于礼物");
        String animation=chatOnly?"":asset(b.get("animation_url"));require(animation.isEmpty()||animation.matches("(?i).+\\.(mp4|webm|gif|webp)(\\?[^<>]*)?"),"动画仅支持MP4、WebM、GIF或WebP");
        Object scope=b.get("room_id");if(scope!=null){scope=id(scope);room((Long)scope,false);}
        Object[] args={kind,name,en,price,priority,duration,asset(b.get("image")),effect,integer(b.getOrDefault("effect_seconds",3),1,15),money(b.getOrDefault("points",1)),yes(b.getOrDefault("ranked",true)),!chatOnly&&yes(b.get("broadcast")),yes(b.get("enabled")),scope,text(b.get("benefits"),500,false),text(b.get("benefits_en"),700,false),yes(b.get("report_enabled")),integer(b.getOrDefault("sort_order",0),0,9999)};
        if(pid==null)pid=db.insert("INSERT INTO live_product(kind,name,name_en,price,priority,duration_seconds,image,effect,effect_seconds,points,ranked,broadcast,enabled,room_id,benefits,benefits_en,report_enabled,sort_order) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",args);
        else {require(db.one("SELECT id FROM live_product WHERE id=? FOR UPDATE",pid)!=null,"配置不存在");List<Object> a=new ArrayList<>(Arrays.asList(args));a.add(pid);db.update("UPDATE live_product SET kind=?,name=?,name_en=?,price=?,priority=?,duration_seconds=?,image=?,effect=?,effect_seconds=?,points=?,ranked=?,broadcast=?,enabled=?,room_id=?,benefits=?,benefits_en=?,report_enabled=?,sort_order=? WHERE id=?",a.toArray());}
        require(db.count("SELECT COUNT(*) FROM live_product_extra WHERE product_id=? AND archived=1",pid)==0,"请先从归档中恢复该配置");
        db.update("INSERT INTO live_product_extra(product_id,animation_url) VALUES(?,?) ON DUPLICATE KEY UPDATE animation_url=VALUES(animation_url)",pid,animation);
        audit(0,operator,"save_product",pid,map("name",name,"price",price),"");return db.one("SELECT * FROM live_product WHERE id=?",pid);
    }
    @Transactional(rollbackFor=Exception.class)
    public void removeProduct(long pid,String operator) {
        available();require(db.one("SELECT id FROM live_product WHERE id=? FOR UPDATE",pid)!=null,"配置不存在");db.update("UPDATE live_product SET enabled=0 WHERE id=?",pid);
        db.update("INSERT INTO live_product_extra(product_id,archived) VALUES(?,1) ON DUPLICATE KEY UPDATE archived=1",pid);audit(0,operator,"archive_product",pid,Collections.emptyMap(),"");
    }
    @Transactional(rollbackFor=Exception.class)
    public void restoreProduct(long pid,String operator) {available();require(db.one("SELECT id FROM live_product WHERE id=? FOR UPDATE",pid)!=null,"配置不存在");db.update("UPDATE live_product_extra SET archived=0 WHERE product_id=?",pid);audit(0,operator,"restore_product",pid,Collections.emptyMap(),"");}
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> apply(long rid,String token,Map<String,Object> b) {
        long uid=user(token);Map<String,Object> r=room(rid,true);active(r,null);
        String kind=text(b.get("kind"),16,true);require(Arrays.asList("free","paid","gift").contains(kind),"申请类型无效");
        // A co-host ban only keeps the user off stage; a participation block also stops gifts.
        allowed(rid,uid,"gift".equals(kind)?"gift":"cohost");
        require(uid!=id(r.get("host_user_id")),"主播不能申请自己的连麦或打赏");require(mediaReady(),"音视频服务暂未就绪");
        // Minor protection: gifts need an approved identity whose reviewer confirmed the holder is an adult.
        if("gift".equals(kind))require(adult(uid),"送礼物前请完成实名核验，并经审核确认已年满18周岁");
        if(agreements==null)require(TERMS_VERSION.equals(b.get("termsVersion"))&&yes(b.get("accepted")),"请阅读并同意本场规则");
        else agreements.accept(uid,"appraisal",b.get("termsVersion"),yes(b.get("accepted")));
        if(phones!=null&&phones.enabled())require(phones.verified(uid,String.valueOf(app.requireUser(token).get("phone"))),"请先完成手机号验证");
        String key=text(b.get("requestKey"),64,true);require(key.matches("[A-Za-z0-9_-]{16,64}"),"请求编号无效");
        Map<String,Object> prior=db.one("SELECT * FROM live_entry WHERE user_id=? AND request_key=?",uid,key);
        if(prior!=null){require(rid==id(prior.get("room_id")),"请求编号已使用");return prior;}
        Map<String,Object> p=null;BigDecimal amount=BigDecimal.ZERO,points=BigDecimal.ZERO;int priority=0,seconds=((Number)r.get("free_seconds")).intValue();
        if(!"gift".equals(kind)) {
            active(r,"paid".equals(kind)?"appraisal":null);require(business(r,"cohost_enabled"),"主播暂未开放连麦");
            require(db.count("SELECT COUNT(*) FROM live_entry WHERE room_id=? AND user_id=? AND active_user_id IS NOT NULL",rid,uid)==0,"您已有排队或待付款申请");
            require(db.count("SELECT COUNT(*) FROM live_entry WHERE room_id=? AND active_user_id IS NOT NULL",rid)<200,"本场排队已满，请稍后再试");
        }
        if("free".equals(kind)) {
            if("appraisal".equals(r.get("mode"))){
            require(business(r,"free_enabled"),"免费鉴宝未开放");
            // Calendar day in business timezone, not the visitor's mutable device clock.
            long used=freeUsed(uid);
            require(used<((Number)r.get("free_daily_limit")).intValue(),"今日免费鉴宝次数已用完");}
        } else {
            require(business(r,"gift".equals(kind)?"gifts_enabled":"paid_enabled"),"本场暂未开放该服务");
            p=db.one("SELECT * FROM live_product WHERE id=? AND enabled=1 FOR UPDATE",id(b.get("productId")));
            require(p!=null&&("gift".equals(kind)?"gift":"tier").equals(p.get("kind")),"该服务已下架");
            Map<String,Object> extra=db.one("SELECT archived,animation_url FROM live_product_extra WHERE product_id=?",p.get("id"));if(extra!=null){require(!yes(extra.get("archived")),"该服务已归档");p.put("animation_url",extra.get("animation_url"));}
            require(p.get("room_id")==null||rid==id(p.get("room_id")),"该服务不适用于本场");
            amount=money(p.get("price"));points=money(p.get("points"));priority=((Number)p.get("priority")).intValue();seconds=((Number)p.get("duration_seconds")).intValue();
            require(money(b.get("price")).compareTo(amount)==0,"价格已变化，请刷新后重新确认");
        }
        if("paid".equals(kind)){
            Object paid=appraisalTiming(r).get("paid_seconds");if(paid!=null)seconds=((Number)paid).intValue();
            p.put("duration_seconds",seconds);
        }
        if(!"gift".equals(kind)&&b.containsKey("duration_seconds"))require(integer(b.get("duration_seconds"),1,999999)==seconds,"鉴宝时长已变化，请重新打开申请并确认");
        long eid=db.insert("INSERT INTO live_entry(room_id,user_id,kind,product_id,product_snapshot,request_key,status,priority,duration_seconds,amount,points,ranked,report_enabled) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",rid,uid,kind,p==null?null:p.get("id"),p==null?("appraisal".equals(r.get("mode"))?null:"{\"genericCohost\":true}"):JSON.toJSONString(p),key,"free".equals(kind)?"waiting":"pending_payment",priority,seconds,amount,points,p==null?0:p.get("ranked"),p==null?0:p.get("report_enabled"));
        if(p!=null)commerce.createOrder(eid,uid,rid,kind,p,amount);
        audit(rid,"user:"+uid,"apply",eid,map("termsVersion",TERMS_VERSION,"kind",kind,"amount",amount),"");
        event(rid,"queue",map("changed",true),null);return db.one("SELECT * FROM live_entry WHERE id=?",eid);
    }
    @Transactional(rollbackFor=Exception.class)
    public void queueAction(long rid,long eid,String token,boolean admin,String operator,Map<String,Object> b) {
        Map<String,Object> r=room(rid,true);Long uid=admin?null:user(token);String action=text(b.get("action"),24,true);
        Map<String,Object> e=db.one("SELECT * FROM live_entry WHERE id=? AND room_id=? FOR UPDATE",eid,rid);require(e!=null,"申请不存在");
        require(!"image".equals(e.get("kind")),"图文鉴宝请从专用服务入口处理");
        if(!admin)operator="user:"+uid;
        long now=db.now();
        if("cancel".equals(action)) {require(uid!=null&&uid==id(e.get("user_id")),"只能取消自己的申请");require(Arrays.asList("waiting","invited").contains(e.get("status")),"该申请不可取消");cancelEntry(e,"用户在接通前取消");}
        else {
            host(r,uid,admin);
            if("remaining_time".equals(action)){
                active(r,null);if(uid!=null)allowed(rid,uid,"view");
                require("connected".equals(e.get("status"))&&r.get("active_entry_id")!=null&&eid==id(r.get("active_entry_id"))&&Arrays.asList("free","paid").contains(e.get("kind")),"当前连麦已变化，请重新读取后调整");
                Map<String,Object> change=calls.adjustRemaining(rid,e,b,now);
                audit(rid,operator,action,eid,change,"");event(rid,"queue",map("timingChanged",true),null);return;
            }
            if("invite".equals(action)) {
                active(r,"paid".equals(e.get("kind"))?"appraisal":null);require(business(r,"cohost_enabled")&&mediaReady(),"连麦未开放");require(r.get("active_entry_id")==null,"请先结束上一位连麦");
                require("waiting".equals(e.get("status")),"该申请不在排队中");allowed(rid,id(e.get("user_id")),"cohost");
                require(e.get("refund_due")==null||epoch(e.get("refund_due"))>now,"已超过接通期限，请等待自动退款");
                Map<String,Object> first=db.one("SELECT id FROM live_entry WHERE room_id=? AND status='waiting' AND (refund_due IS NULL OR refund_due>CURRENT_TIMESTAMP(3)) ORDER BY pinned DESC,priority DESC,created_at,id LIMIT 1",rid);
                require(first!=null&&eid==id(first.get("id")),"请按队列顺序接通，或先置顶指定用户");
                db.update("UPDATE live_entry SET status='invited',invited_at=CURRENT_TIMESTAMP(3),host_ready=0,guest_ready=0 WHERE id=?",eid);
                db.update("UPDATE live_room SET active_entry_id=? WHERE id=?",eid,rid);
            } else if("pin".equals(action)){require("waiting".equals(e.get("status")),"仅排队申请可置顶");db.update("UPDATE live_entry SET pinned=0 WHERE room_id=? AND status='waiting'",rid);db.update("UPDATE live_entry SET pinned=1 WHERE id=?",eid);}
            else if("mute".equals(action)){require("connected".equals(e.get("status")),"该申请尚未接通");db.update("UPDATE live_entry SET host_muted=1-host_muted WHERE id=?",eid);}
            else if("hangup".equals(action)){require(Arrays.asList("invited","connected").contains(e.get("status")),"当前没有连麦");if("connected".equals(e.get("status")))finish(rid,eid,now);else cancelEntry(e,"主播在接通前取消");}
            else if("report".equals(action)){require(db.count("SELECT COUNT(*) FROM live_appraisal_report WHERE entry_id=?",eid)==0,"请从图文报告入口创建新版本，已发布版本不可覆盖");require(yes(e.get("report_enabled"))&&"completed".equals(e.get("status")),"仅已完成的报告套餐可出具说明");db.update("UPDATE live_entry SET report=?,report_en=?,report_by=? WHERE id=?",text(b.get("report"),10000,true),text(b.get("report_en"),15000,true),operator,eid);}
            else throw new ServiceException("不支持的队列操作");
        }
        audit(rid,operator,action,eid,Collections.emptyMap(),"");event(rid,"queue",map("changed",true),null);
    }
    @Transactional(rollbackFor=Exception.class)
    public void connected(long rid,long eid,String token) {
        connection(rid,eid,token,true);
    }
    @Transactional(rollbackFor=Exception.class)
    public void connection(long rid,long eid,String token,boolean ready) {
        long uid=user(token);Map<String,Object> r=room(rid,true);active(r,null);
        Map<String,Object> e=db.one("SELECT * FROM live_entry WHERE id=? AND room_id=? FOR UPDATE",eid,rid);require(e!=null&&r.get("active_entry_id")!=null&&eid==id(r.get("active_entry_id")),"连麦邀请已失效");
        boolean host=uid==id(r.get("host_user_id"));require(host||uid==id(e.get("user_id")),"无权确认此连麦");
        allowed(rid,id(e.get("user_id")),"cohost");
        long now=db.now();require(Arrays.asList("invited","connected").contains(e.get("status")),"连麦已结束");
        if("invited".equals(e.get("status")))require(now-epoch(e.get("invited_at"))<30000&&(e.get("refund_due")==null||epoch(e.get("refund_due"))>now),"已超过接通期限");
        calls.heartbeat(eid,host,ready,now);reconcileCall(r,e,now);
        event(rid,"queue",map("changed",true),null);
    }
    void reconcileCall(Map<String,Object> r,Map<String,Object> e,long now) {
        long rid=id(r.get("id")),eid=id(e.get("id"));
        calls.refresh(rid,e,now);
        if("invited".equals(e.get("status"))&&"live".equals(r.get("status"))&&calls.ready(rid,eid,now)) {
            if(now-epoch(e.get("invited_at"))>=30000||(e.get("refund_due")!=null&&epoch(e.get("refund_due"))<=now))return;
            allowed(rid,id(e.get("user_id")),"cohost");
            if("free".equals(e.get("kind"))&&!genericCohost(e)) {
                orders.lockUserBalanceById(id(e.get("user_id"))); // serialize free quota across rooms
                long used=freeUsed(id(e.get("user_id")));
                require(used<((Number)r.get("free_daily_limit")).intValue(),"今日免费次数已用完");
            }
            db.update("UPDATE live_entry SET status='connected',connected_at=CURRENT_TIMESTAMP(3) WHERE id=?",eid);
            calls.start(eid,now);
            audit(rid,"media","connected",eid,map("proof","cloud_and_bilateral_heartbeat"),"");
        } else if("connected".equals(e.get("status"))&&calls.refresh(rid,e,now)==0){
            finish(rid,eid,now);
        }
    }
    void finish(long rid,long eid,long now) {
        Map<String,Object> e=db.one("SELECT * FROM live_entry WHERE id=? FOR UPDATE",eid);
        if(e==null||!"connected".equals(e.get("status")))return;
        calls.pause(eid,now);
        db.update("UPDATE live_entry SET status='completed',ended_at=? WHERE id=?",new Timestamp(now),eid);
        revoke(rid,"guest_"+eid,90);
        db.update("UPDATE live_room SET active_entry_id=NULL WHERE id=? AND active_entry_id=?",rid,eid);
        commerce.complete(e);event(rid,"queue",map("changed",true),null);
    }
    List<Map<String,Object>> queued(long rid) {return db.list("SELECT * FROM live_entry WHERE room_id=? AND kind IN ('free','paid') AND status IN ('waiting','invited') ORDER BY id FOR UPDATE",rid);}
    void cancelEntry(Map<String,Object> e,String reason) {
        long eid=id(e.get("id")),rid=id(e.get("room_id"));
        revoke(rid,"guest_"+eid,90);
        if(e.get("order_id")!=null)commerce.refund(e,reason);
        else db.update("UPDATE live_entry SET status='cancelled',ended_at=CURRENT_TIMESTAMP(3) WHERE id=?",eid);
        db.update("UPDATE live_room SET active_entry_id=NULL WHERE id=? AND active_entry_id=?",rid,eid);
        event(rid,"queue",map("changed",true),null);
    }
    public List<Map<String,Object>> mine(String token) {long uid=user(token);available();return db.list("SELECT e.*,r.title,r.title_en FROM live_entry e JOIN live_room r ON r.id=e.room_id WHERE e.user_id=? ORDER BY e.id DESC LIMIT 100",uid);}
    public List<Map<String,Object>> events(long rid,long after) {return events(rid,after,null);}
    public List<Map<String,Object>> events(long rid,long after,String token) {
        Map<String,Object> r=room(rid,false),u=app.optionalUser(token);Long uid=u==null?null:id(u.get("userId"));
        require(!"draft".equals(r.get("status"))||(uid!=null&&uid==id(r.get("host_user_id"))),"本场尚未公开");
        if(uid!=null)allowed(rid,uid,"view");
        // Open at the latest window, then drain every unseen event before advancing the cursor.
        String order=after>0?"ASC":"DESC";
        return db.list("SELECT id,kind,payload,created_at FROM live_event WHERE room_id=? AND id>? AND kind<>'chat_removed' ORDER BY id "+order+" LIMIT 80",rid,Math.max(0,after));
    }
    long chatAuthorId(long rid,long eid){Map<String,Object> e=db.one("SELECT user_id FROM live_event WHERE id=? AND room_id=? AND kind IN ('chat','chat_removed')",eid,rid);require(e!=null&&e.get("user_id")!=null,"聊天消息不存在");return id(e.get("user_id"));}
    /** Moderators act on a message; the author's account number never leaves the server. */
    @Transactional(readOnly=true)
    public Map<String,Object> chatAuthor(long rid,long eid,String token,boolean admin) {
        host(room(rid,false),admin?null:user(token),admin);long uid=chatAuthorId(rid,eid);
        Map<String,Object> x=db.one("SELECT blocked,muted,cohost_banned FROM live_restriction WHERE room_id=? AND user_id=?",rid,uid);
        Object nickname=db.one("SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.nickname')) nickname FROM live_event WHERE id=?",eid).get("nickname");
        return map("eventId",eid,"nickname",nickname,"blocked",x!=null&&yes(x.get("blocked")),"muted",x!=null&&yes(x.get("muted")),"cohost_banned",x!=null&&yes(x.get("cohost_banned")));
    }
    /** Hidden from viewers and retracted from open rooms; the text stays in the event log for review. */
    @Transactional(rollbackFor=Exception.class)
    public void removeChat(long rid,long eid,String token,boolean admin,String operator,Map<String,Object> b) {
        host(room(rid,true),admin?null:user(token),admin);if(!admin)operator="user:"+user(token);String reason=text(b.get("reason"),255,true);
        Map<String,Object> e=db.one("SELECT user_id FROM live_event WHERE id=? AND room_id=? AND kind='chat' FOR UPDATE",eid,rid);
        if(e==null){chatAuthorId(rid,eid);return;}
        db.update("UPDATE live_event SET kind='chat_removed' WHERE id=?",eid);
        audit(rid,operator,"remove_chat",eid,map("reason",reason,"userId",e.get("user_id")),"");event(rid,"retract",map("eventId",eid),null);
    }
    @Transactional(rollbackFor=Exception.class)
    public void chat(long rid,String token,Map<String,Object> b) {
        long uid=user(token);Map<String,Object> r=room(rid,true);active(r,null);allowed(rid,uid,"chat");String message=text(b.get("text"),200,true);
        require(db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND user_id=? AND kind='chat' AND created_at>DATE_SUB(NOW(),INTERVAL 3 SECOND)",rid,uid)==0,"消息发送过快");
        for(Map<String,Object> k:db.list("SELECT word FROM live_keyword"))require(!message.toLowerCase(Locale.ROOT).contains(k.get("word").toString().toLowerCase(Locale.ROOT)),"消息包含不适宜内容，请修改");
        int memberLevel=LiveGiftMembership.level(LiveGiftMembership.points(db,rid,uid));
        event(rid,"chat",map("nickname",mask(app.requireUser(token).get("nickname")),"text",message,"memberLevel",memberLevel),uid);
    }
    @Transactional(rollbackFor=Exception.class)
    public void restrict(long rid,String token,boolean admin,String operator,Map<String,Object> b) {
        available();require(rid>=0,"场次编号无效");
        if(rid==0)require(admin,"仅运营可设置全平台限制");else host(room(rid,true),admin?null:user(token),admin);
        // A chat message identifies its author for this room's moderators without exposing the account number.
        if(!admin)operator="user:"+user(token);long uid=b.get("eventId")==null?id(b.get("userId")):chatAuthorId(rid,id(b.get("eventId")));String reason=text(b.get("reason"),255,true);
        require(orders.selectUserById(uid)!=null,"会员不存在");
        db.update("INSERT INTO live_restriction(room_id,user_id,blocked,muted,cohost_banned,reason,operator) VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE blocked=VALUES(blocked),muted=VALUES(muted),cohost_banned=VALUES(cohost_banned),reason=VALUES(reason),operator=VALUES(operator)",rid,uid,yes(b.get("blocked")),yes(b.get("muted")),yes(b.get("cohost_banned")),reason,operator);
        audit(rid,operator,"restrict",uid,map("reason",reason,"blocked",yes(b.get("blocked")),"muted",yes(b.get("muted")),"cohost_banned",yes(b.get("cohost_banned")),"eventId",b.get("eventId")),"");event(rid,"state",map("changed",true),null);
    }
    @Transactional(rollbackFor=Exception.class)
    public void verify(long uid,Map<String,Object> b,String operator) {
        available();
        recordVerification(uid,b,operator);
    }
    void recordVerification(long uid,Map<String,Object> b,String operator) {
        String status=text(b.get("status"),16,true);require(Arrays.asList("approved","rejected").contains(status),"核验状态无效");
        require(orders.selectUserById(uid)!=null,"会员不存在");String ref=text(b.get("reference"),120,true);
        db.update("INSERT INTO live_verification(user_id,status,reference,operator) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE status=VALUES(status),reference=VALUES(reference),operator=VALUES(operator),updated_at=CURRENT_TIMESTAMP(3)",uid,status,ref,operator);
        // The reviewer's adult confirmation gates gifts; a rejected identity never keeps it.
        boolean adult="approved".equals(status)&&yes(b.get("adult"));
        db.update("INSERT INTO live_age_check(user_id,adult,operator) VALUES(?,?,?) ON DUPLICATE KEY UPDATE adult=VALUES(adult),operator=VALUES(operator),updated_at=CURRENT_TIMESTAMP(3)",uid,adult,operator);
        audit(0,operator,"verification",uid,map("status",status,"reference",ref,"adult",adult),"");
    }
    public List<Map<String,Object>> audit(long rid) {available();return db.list("SELECT * FROM live_audit WHERE room_id=? ORDER BY id DESC LIMIT 500",rid);}
    void audit(long rid,String actor,String action,Long subject,Map<String,Object> detail,String ip) {db.insert("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) VALUES(?,?,?,?,?,?)",rid,actor,action,subject,JSON.toJSONString(detail),ip);}
    void event(long rid,String kind,Map<String,Object> payload,Long uid) {db.insert("INSERT INTO live_event(room_id,kind,payload,user_id) VALUES(?,?,?,?)",rid,kind,JSON.toJSONString(payload),uid);db.update("UPDATE live_room SET version=version+1 WHERE id=?",rid);}
    void revoke(long rid,String rtcUser,int seconds) {db.update("INSERT INTO live_media_revoke(room_id,rtc_user_id,until_at) VALUES(?,?,DATE_ADD(NOW(),INTERVAL ? SECOND)) ON DUPLICATE KEY UPDATE until_at=VALUES(until_at),next_attempt=NULL",rid,rtcUser,seconds);}
    static String asset(Object raw) {String s=text(raw,255,false);require(s.isEmpty()||s.matches("/profile/[A-Za-z0-9_./-]+")||s.matches("https://[^\\s<>]+"),"请使用上传的图片或HTTPS图片地址");return s;}
}
