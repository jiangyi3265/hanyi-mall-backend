package com.ruoyi.auction.live;

import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Public, paged pre-sale catalogue and opt-in session notices. No cloud push is implied. */
@Service
public class LiveShowcase {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired com.ruoyi.auction.service.AuctionAppService app;
    private long viewer(String token){Map<String,Object>u=app.optionalUser(token);return u==null?0:id(u.get("userId"));}
    @Transactional(readOnly=true)
    public Map<String,Object> rooms(String token,String state,String search,boolean mine,int page){
        live.available();int off=LiveCatalogue.offset(page);long uid=mine?live.user(token):viewer(token);
        require(Arrays.asList("all","preview","live","ended").contains(state),"场次筛选无效");String term=text(search,80,false);
        // LOCATE treats % and _ as literal characters, rather than unexpected search wildcards.
        String from=" FROM live_room r LEFT JOIN live_schedule x ON x.room_id=r.id LEFT JOIN live_room_subscription s ON s.room_id=r.id AND s.user_id=? WHERE r.mode='auction' AND r.status IN ('preview','live','ended') AND (?='all' OR r.status=?) AND (?='' OR LOCATE(?,r.title)>0 OR LOCATE(?,r.title_en)>0) AND (?=0 OR s.active=1) AND NOT EXISTS(SELECT 1 FROM live_restriction b WHERE b.user_id=? AND b.room_id IN (0,r.id) AND b.blocked=1)";
        Object[] args={uid,state,state,term,term,term,mine,uid};List<Object> rowArgs=new ArrayList<>(Arrays.asList(args));rowArgs.add(off);
        return map("rows",db.list("SELECT r.id,r.title,r.title_en,r.cover,r.status,UNIX_TIMESTAMP(x.planned_at)*1000 planned_ms,COALESCE(s.active,0) subscribed,(SELECT COUNT(*) FROM live_lot l JOIN auc_auction a ON a.auction_id=l.auction_id JOIN auc_goods g ON g.goods_id=a.goods_id WHERE l.room_id=r.id AND g.storefront_hidden=0 AND g.audit_status='approved') lots"+from+" ORDER BY CASE r.status WHEN 'live' THEN 0 WHEN 'preview' THEN 1 ELSE 2 END,COALESCE(x.planned_at,'2099-01-01'),r.id DESC LIMIT 20 OFFSET ?",rowArgs.toArray()),"total",db.count("SELECT COUNT(*)"+from,args),"pageNum",page);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> lots(long rid,String token,int page){
        Map<String,Object> r=live.room(rid,false);require("auction".equals(r.get("mode"))&&!"draft".equals(r.get("status")),"本场尚未公开");long uid=viewer(token);if(uid!=0)live.allowed(rid,uid,"view");int off=LiveCatalogue.offset(page);
        String from=" FROM live_lot l JOIN auc_auction a ON a.auction_id=l.auction_id JOIN auc_goods g ON g.goods_id=a.goods_id LEFT JOIN live_lot_detail x ON x.auction_id=a.auction_id LEFT JOIN live_reservation v ON v.auction_id=a.auction_id AND v.user_id=? WHERE l.room_id=? AND g.storefront_hidden=0 AND g.audit_status='approved'";
        Map<String,Object> schedule=db.one("SELECT UNIX_TIMESTAMP(planned_at)*1000 planned_ms FROM live_schedule WHERE room_id=?",rid);
        return map("room",map("id",rid,"title",r.get("title"),"title_en",r.get("title_en"),"cover",r.get("cover"),"status",r.get("status"),"planned_ms",schedule==null?null:schedule.get("planned_ms")),"subscribed",db.count("SELECT COUNT(*) FROM live_room_subscription WHERE room_id=? AND user_id=? AND active=1",rid,uid)>0,
          "rows",db.list("SELECT a.auction_id,g.goods_id,g.title,x.title_en,g.cover_image,g.material,g.size_text,a.start_price,a.current_price,a.deposit_amount,a.bid_increment,a.status,UNIX_TIMESTAMP(x.planned_at)*1000 planned_ms,COALESCE(v.active,0) reserved"+from+" ORDER BY l.sort_order,a.auction_id LIMIT 20 OFFSET ?",uid,rid,off),"total",db.count("SELECT COUNT(*)"+from,uid,rid),"pageNum",page);
    }
    @Transactional(rollbackFor=Exception.class)
    public void subscribe(long rid,String token,boolean on){
        long uid=live.user(token);Map<String,Object>r=live.room(rid,true);
        require("auction".equals(r.get("mode")),"仅竞拍场次支持订阅");
        if(on){require(Arrays.asList("preview","live").contains(r.get("status")),"仅预告或直播中场次可订阅");live.allowed(rid,uid,"view");}
        db.update("INSERT INTO live_room_subscription(user_id,room_id,active) VALUES(?,?,?) ON DUPLICATE KEY UPDATE active=VALUES(active)",uid,rid,on);
        live.audit(rid,"user:"+uid,on?"subscribe_room":"unsubscribe_room",rid,Collections.emptyMap(),"");
    }
    static void notifyRoom(LiveStore db,long rid,String kind,String key){
        db.update("INSERT IGNORE INTO live_session_notice(user_id,room_id,kind,event_key,title,title_en) SELECT s.user_id,r.id,?,?,r.title,r.title_en FROM live_room_subscription s JOIN live_room r ON r.id=s.room_id WHERE s.room_id=? AND s.active=1 AND r.status<>'draft'",kind,key,rid);
    }
    @Scheduled(fixedDelay=15000,initialDelay=20000)
    public void remind(){if(!live.enabled())return;for(Map<String,Object>r:db.list("SELECT r.id,UNIX_TIMESTAMP(x.planned_at)*1000 planned_ms FROM live_room r JOIN live_schedule x ON x.room_id=r.id WHERE r.status='preview' AND x.planned_at BETWEEN NOW() AND DATE_ADD(NOW(),INTERVAL 5 MINUTE)"))notifyRoom(db,id(r.get("id")),"session_soon","soon:"+r.get("planned_ms"));}
}
