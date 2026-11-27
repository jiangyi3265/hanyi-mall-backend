package com.ruoyi.auction.live;

import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.LoggerFactory;
import static com.ruoyi.auction.live.LiveRules.*;

/** A default creates a NEW lot with the same stock; old bids/orders remain immutable.
 * The new lot is a preview. A host explicitly starts its countdown in a live room.
 */
@Service
public class LiveRelist {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired PlatformTransactionManager transactions;
    @Scheduled(fixedDelay=10000,initialDelay=20000)
    public void tick() {
        if(!live.enabled())return;
        for(Map<String,Object> o:db.list("SELECT o.order_id FROM auc_order o JOIN live_lot l ON l.auction_id=o.auction_id LEFT JOIN live_relist x ON x.order_id=o.order_id JOIN auc_auction a ON a.auction_id=l.auction_id JOIN auc_goods g ON g.goods_id=a.goods_id WHERE o.status='cancelled' AND x.order_id IS NULL AND g.storefront_hidden=0 ORDER BY o.order_id LIMIT 50")) {
            try {new TransactionTemplate(transactions).execute(s->{relist(id(o.get("order_id")));return null;});}
            catch(RuntimeException ex){LoggerFactory.getLogger(getClass()).warn("Live relist order {} requires retry: {}",o.get("order_id"),ex.getClass().getSimpleName());}
        }
    }
    public void relist(long oid) {
        Map<String,Object> o=db.one("SELECT * FROM auc_order WHERE order_id=? FOR UPDATE",oid);
        require(o!=null&&"cancelled".equals(o.get("status")),"仅关闭的未付款订单可重拍");
        if(db.one("SELECT order_id FROM live_relist WHERE order_id=?",oid)!=null)return;
        require(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=? AND status='success'",oid)==0,"已有成功收款，请先核查");
        long aid=id(o.get("auction_id"));Map<String,Object> a=db.one("SELECT a.*,l.room_id,l.sort_order FROM auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id WHERE a.auction_id=? FOR UPDATE",aid);
        require(a!=null,"非直播拍品");
        Map<String,Object> g=db.one("SELECT * FROM auc_goods WHERE goods_id=? FOR UPDATE",a.get("goods_id"));
        if (g!=null && yes(g.get("storefront_hidden"))) return;
        require(g!=null&&((Number)g.get("stock")).intValue()==1&&!yes(g.get("has_skus")),"重拍拍品库存异常，需人工核查");
        Map<String,Object> room=live.room(id(a.get("room_id")),true);
        // Copy only approved product fields. No old sales, order, deposit or bid state is copied.
        String columns="merchant_id,artist_id,category_id,title,subtitle,cover_image,images,description,material,size_text,scene_text,subject_text,price,market_price,weight_grams,art_category,trade_terms,video_url,distribution_rate";
        long gid=db.insert("INSERT INTO auc_goods("+columns+",stock,sales,goods_type,status,audit_status) SELECT "+columns+",1,0,'auction','on_sale',audit_status FROM auc_goods WHERE goods_id=?",g.get("goods_id"));
        db.update("UPDATE auc_goods SET stock=0,status='off_sale',storefront_hidden=1,version=version+1 WHERE goods_id=?",g.get("goods_id"));
        long next=db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status,rule_snapshot,deposit_ratio) VALUES(?,?,?,?,?,NOW(),DATE_ADD(NOW(),INTERVAL 365 DAY),'preview',?,?)",gid,a.get("start_price"),a.get("start_price"),a.get("bid_increment"),a.get("deposit_amount"),a.get("rule_snapshot"),a.get("deposit_ratio"));
        long rid=id(a.get("room_id"));
        if("ended".equals(room.get("status"))) {
            rid=db.insert("INSERT INTO live_room(title,title_en,host_user_id,mode,status,cover) VALUES(?,?,?,'auction','preview',?)",room.get("title"),room.get("title_en"),room.get("host_user_id"),room.get("cover"));
        }
        db.update("INSERT INTO live_lot(auction_id,room_id,sort_order) VALUES(?,?,?)",next,rid,a.get("sort_order"));
        // Preserve bilingual content and duration, but do not reuse an expired schedule.
        db.update("INSERT INTO live_lot_detail(auction_id,title_en,description_en,duration_seconds) SELECT ?,title_en,description_en,duration_seconds FROM live_lot_detail WHERE auction_id=?",next,aid);
        db.update("UPDATE live_room SET active_auction_id=NULL,version=version+1 WHERE id=? AND active_auction_id=?",a.get("room_id"),aid);
        db.update("INSERT INTO live_relist(auction_id,order_id,status,new_auction_id,new_room_id) VALUES(?,?,'completed',?,?)",aid,oid,next,rid);
        live.audit(rid,"system","relist",next,map("priorAuctionId",aid,"priorOrderId",oid,"priorGoodsId",g.get("goods_id"),"newGoodsId",gid),"");
        live.event(rid,"state",map("changed",true),null);
    }
}
