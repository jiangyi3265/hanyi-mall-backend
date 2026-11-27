package com.ruoyi.auction.live;

import java.util.*;
import com.ruoyi.auction.service.TradeTerms;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;
import static com.ruoyi.auction.live.LiveRules.*;

/** Enforced inside the existing bid/deposit transactions, including old API routes. */
@Component
public class LiveAuctionGuard {
    @Autowired LiveStore db;
    @Value("${live.enabled:false}") boolean enabled;
    @Autowired(required=false) com.ruoyi.auction.service.PhoneVerification phones;
    public static boolean isLive(Map<String,Object> auction) {return auction!=null&&"live".equals(TradeTerms.read(auction.get("ruleSnapshot")).get("channel"));}
    public void check(Map<String,Object> auction,long uid,boolean bid) {
        if(!isLive(auction))return;require(enabled,"直播竞拍暂未开放");
        Map<String,Object> r=db.one("SELECT r.* FROM live_room r JOIN live_lot l ON l.room_id=r.id WHERE l.auction_id=? FOR UPDATE",auction.get("auctionId"));
        require(r!=null&&Arrays.asList("preview","live").contains(r.get("status")),"直播间尚未开放或已结束");
        require(uid!=id(r.get("host_user_id")),"主播不能参与自己的竞拍");
        require(db.count("SELECT COUNT(*) FROM live_verification WHERE user_id=? AND status='approved'",uid)==1,"直播参拍前请完成实名核验");
        if(phones!=null&&phones.enabled())require(db.count("SELECT COUNT(*) FROM auc_phone_verified v JOIN auc_user u ON u.user_id=v.user_id AND u.phone=v.phone WHERE v.user_id=?",uid)==1,"请先完成手机号验证");
        require(db.count("SELECT COUNT(*) FROM live_restriction WHERE user_id=? AND room_id IN (0,?) AND blocked=1",uid,r.get("id"))==0,"参拍权限已被限制");
        if(bid)require("live".equals(r.get("status"))&&"auction".equals(r.get("mode"))&&Objects.equals(r.get("active_auction_id"),auction.get("auctionId")),"本拍品当前不在直播竞拍中");
    }
    /** Called with the auction and room locked, in the same transaction as the accepted bid. */
    public void auditBid(Map<String,Object> auction,long uid,Map<String,Object> bid,String ip,boolean automatic) {
        if(!enabled)return;
        long aid=id(auction.get("auctionId")),bidId=id(bid.get("bidId"));
        Set<Long> rooms=new TreeSet<>();
        if(isLive(auction)) {
            Map<String,Object> lot=db.one("SELECT room_id FROM live_lot WHERE auction_id=?",aid);
            require(lot!=null,"直播拍品关联已失效");
            rooms.add(id(lot.get("room_id")));
        }
        for(Map<String,Object> link:LiveCatalogue.auctionRooms(db,aid,null))rooms.add(id(link.get("room_id")));
        if(rooms.isEmpty())return;
        Map<String,Object> bidder=db.one("SELECT nickname FROM auc_user WHERE user_id=?",uid);
        String amount=new java.math.BigDecimal(bid.get("amount").toString()).setScale(2).toPlainString();
        Map<String,Object> payload=map("bidId",bidId,"auctionId",auction.get("auctionId"),
            "nickname",mask(bidder==null?null:bidder.get("nickname")),"amount",amount,"currency","CNY","automatic",automatic);
        for(long roomId:rooms) {
            if(db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND bid_id=?",roomId,bidId)>0)continue;
            db.update("INSERT INTO live_event(room_id,kind,payload,user_id,bid_id) VALUES(?,'bid',?,?,?)",
                roomId,com.alibaba.fastjson2.JSON.toJSONString(payload),uid,bidId);
            db.update("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) VALUES(?,?,'bid',?,?,?)",roomId,"user:"+uid,bidId,com.alibaba.fastjson2.JSON.toJSONString(map("amount",bid.get("amount"),"auctionId",auction.get("auctionId"))),ip==null?"":ip);
            // LiveSocket consumes this bump after commit; rollbacks publish neither the bid nor its event.
            db.update("UPDATE live_room SET version=version+1 WHERE id=?",roomId);
        }
    }
    /** Settlement runs in the shared auction scheduler; bump the room so viewers see the result without waiting for a poll. */
    public void settled(Map<String,Object> auction) {
        if(isLive(auction))db.update("UPDATE live_room r JOIN live_lot l ON l.room_id=r.id SET r.version=r.version+1 WHERE l.auction_id=?",auction.get("auctionId"));
        if(enabled)db.update("UPDATE live_room r JOIN live_room_auction_link k ON k.room_id=r.id SET r.version=r.version+1"+
                " WHERE k.auction_id=? AND r.status IN ('preview','live')",auction.get("auctionId"));
    }
}
