package com.ruoyi.auction.live;

import java.util.*;
import java.math.BigDecimal;
import java.util.function.BiConsumer;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.TradeTerms;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import static com.ruoyi.auction.live.LiveRules.*;

/** Invoked only inside AuctionAppService's auction-locked transaction. Caps never enter public views or audit exports. */
@Component
public class LiveProxyBids {
    public static final int RESPONSE_DELAY_SECONDS = 10;
    @Autowired LiveStore db;
    @Autowired AuctionMapper orders;
    @Autowired LiveAuctionGuard guard;
    @Autowired LiveAgreements agreements;

    public Map<String,Object> mine(long aid,long uid) {
        return mine(aid,uid,null);
    }
    public Map<String,Object> mine(long aid,long uid,Long roomId) {
        Map<String,Object> a=orders.lockAuctionById(aid);
        require(a!=null,"拍品不存在");
        Map<String,Object> own=db.one("SELECT maximum,active,revision,UNIX_TIMESTAMP(priority_at)*1000 priority_ms FROM live_proxy_bid WHERE auction_id=? AND user_id=?",aid,uid);
        if(own==null) {
            boolean visible=LiveAuctionGuard.isLive(a)
                ? db.count("SELECT COUNT(*) FROM live_lot l JOIN live_room r ON r.id=l.room_id WHERE l.auction_id=? AND r.status<>'draft'",aid)==1
                : roomId!=null && orders.countStoreAuctionLink(aid,roomId)==1;
            require(visible,"本场尚未公开或拍品已移除");
        }
        return map("instruction",own,"auctionStatus",a.get("status"),"currentPrice",a.get("currentPrice"),"increment",a.get("bidIncrement"),"leading",Objects.equals(a.get("winnerUserId"),uid));
    }
    public void configure(Map<String,Object> a,long uid,Map<String,Object>b,String ip) {
        require(a!=null,"拍品不存在");long aid=id(a.get("auctionId"));
        Map<String,Object> prior=db.one("SELECT * FROM live_proxy_bid WHERE auction_id=? AND user_id=? FOR UPDATE",aid,uid);
        long revision=prior==null?0:id(prior.get("revision"));
        require(b.get("revision")!=null&&Long.toString(revision).equals(b.get("revision").toString()),"代理设置已变更，请刷新后重试");
        require(b.get("active") instanceof Boolean,"代理状态无效");
        if(!yes(b.get("active"))) {
            db.update("UPDATE live_proxy_bid SET active=0,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE auction_id=? AND user_id=?",aid,uid);
            if(prior!=null)record(aid,uid,ip);
            audit(aid,uid,"stop_proxy",ip);return;
        }
        Long sourceRoom=null;
        if(LiveAuctionGuard.isLive(a)) {
            guard.check(a,uid,true);
        } else {
            sourceRoom=id(b.get("sourceRoomId"));
            require(guard.enabled && db.count("SELECT COUNT(*) FROM live_room r WHERE r.id=? AND r.status='live' AND r.mode='auction' AND r.host_user_id<>? AND NOT EXISTS(SELECT 1 FROM live_restriction x WHERE x.room_id IN (0,r.id) AND x.user_id=? AND x.blocked=1)",sourceRoom,uid,uid)==1
                    && orders.countStoreAuctionLink(aid,sourceRoom)==1,"当前不能在此直播间设置该拍品的代理");
        }
        long now=db.now();
        require("running".equals(a.get("status"))&&epoch(a.get("startTime"))<=now&&epoch(a.get("endTime"))>now,"仅竞拍中可设置代理出价");
        require(db.count("SELECT COUNT(*) FROM auc_deposit WHERE auction_id=? AND user_id=? AND status='frozen'",aid,uid)==1,"请先缴纳本拍品保证金");
        require(db.count("SELECT COUNT(*) FROM auc_merchant WHERE merchant_id=? AND user_id=?",a.get("merchantId"),uid)==0,"不能参与自己店铺拍品的竞价");
        require(yes(b.get("accepted")),"请确认代理上限及成交付款责任");
        BigDecimal cap=TradeTerms.money(b.get("maximum"),"代理上限须为有效金额，最多两位小数");
        BigDecimal price=new BigDecimal(a.get("currentPrice").toString()),increment=new BigDecimal(a.get("bidIncrement").toString());
        BigDecimal minimum=Objects.equals(a.get("winnerUserId"),uid)?price:price.add(increment);
        require(cap.compareTo(minimum)>=0,"代理上限不得低于当前有效最低出价");
        agreements.accept(uid,"auction",b.get("termsVersion"),true);
        // A changed/re-enabled cap gets a new priority; merely saving the same cap cannot jump the queue.
        boolean keep=prior!=null&&yes(prior.get("active"))&&cap.compareTo(new BigDecimal(prior.get("maximum").toString()))==0;
        // Authentication may already have opened a repeatable-read snapshot before waiting for
        // the auction lock. Read current instructions, not that older snapshot, for both priority and matching.
        long priority=keep?id(prior.get("priority_seq")):db.list("SELECT priority_seq FROM live_proxy_bid WHERE auction_id=? FOR UPDATE",aid).stream().mapToLong(x->id(x.get("priority_seq"))).max().orElse(0)+1;
        db.update("INSERT INTO live_proxy_bid(auction_id,user_id,maximum,terms_version,priority_seq,source_room_id) VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE maximum=VALUES(maximum),priority_seq=VALUES(priority_seq),source_room_id=VALUES(source_room_id),active=1,revision=revision+1,priority_at=IF(?,priority_at,CURRENT_TIMESTAMP(3)),updated_at=CURRENT_TIMESTAMP(3),terms_version=VALUES(terms_version)",aid,uid,cap,b.get("termsVersion"),priority,sourceRoom,keep);
        record(aid,uid,ip);audit(aid,uid,"set_proxy",ip);
    }
    private void record(long aid,long uid,String ip) {
        db.update("INSERT INTO live_proxy_authorization(auction_id,user_id,maximum,active,revision,priority_seq,terms_version,ip) SELECT auction_id,user_id,maximum,active,revision,priority_seq,terms_version,? FROM live_proxy_bid WHERE auction_id=? AND user_id=?",ip==null?"":ip,aid,uid);
    }
    private void audit(long aid,long uid,String action,String ip) {
        db.update("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) SELECT room_id,?,?,?,'{}',? FROM live_lot WHERE auction_id=?","user:"+uid,action,aid,ip==null?"":ip,aid);
    }
    /** The auction lock serializes triggers with the worker, including changes to an existing deadline. */
    public void schedule(long aid) {
        Map<String,Object> auction = orders.lockAuctionById(aid);
        if (!LiveAuctionGuard.isLive(auction) && db.list("SELECT id FROM live_proxy_bid WHERE auction_id=? AND source_room_id IS NOT NULL LIMIT 1 FOR UPDATE",aid).isEmpty()) return;
        if (!"running".equals(auction.get("status")) || epoch(auction.get("endTime")) <= db.now()
                || db.list("SELECT id FROM live_proxy_bid WHERE auction_id=? AND active=1 FOR UPDATE", aid).isEmpty()) {
            cancelPending(aid);
            return;
        }
        db.update("INSERT INTO live_proxy_response(auction_id,due_at) VALUES(?,TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(3))) "
                + "ON DUPLICATE KEY UPDATE due_at=VALUES(due_at)", aid, RESPONSE_DELAY_SECONDS);
    }

    /** Caller holds the auction lock. Cancellation and the triggering action commit together. */
    public void cancelPending(long aid) {
        db.update("DELETE FROM live_proxy_response WHERE auction_id=?", aid);
    }

    public boolean respond(long aid,BiConsumer<Long,BigDecimal> place) {
        Map<String,Object> a=orders.lockAuctionById(aid);
        Map<String,Object> pending = db.one("SELECT due_at FROM live_proxy_response WHERE auction_id=? FOR UPDATE", aid);
        if (pending == null || epoch(pending.get("due_at")) > db.now()) return false;
        // Consumption and the accepted bid share a transaction. Failures leave the task available for retry.
        cancelPending(aid);
        if(a==null||!guard.enabled||!"running".equals(a.get("status"))||epoch(a.get("endTime"))<=db.now())return false;
        // Recheck revocation for every response, even if its owner's browser is closed.
        String phone=guard.phones!=null&&guard.phones.enabled()?" AND EXISTS(SELECT 1 FROM auc_phone_verified v WHERE v.user_id=p.user_id AND v.phone=u.phone)":"";
        List<Map<String,Object>> candidates=LiveAuctionGuard.isLive(a) ? db.list("SELECT p.user_id,p.maximum FROM live_proxy_bid p JOIN auc_user u ON u.user_id=p.user_id JOIN live_lot l ON l.auction_id=p.auction_id JOIN live_room r ON r.id=l.room_id WHERE p.auction_id=? AND p.active=1 AND u.status=1 AND u.password_change_required=0 AND r.status='live' AND r.mode='auction' AND r.active_auction_id=p.auction_id AND p.user_id<>r.host_user_id AND EXISTS(SELECT 1 FROM live_verification v WHERE v.user_id=p.user_id AND v.status='approved') AND EXISTS(SELECT 1 FROM auc_deposit d WHERE d.auction_id=p.auction_id AND d.user_id=p.user_id AND d.status='frozen') AND NOT EXISTS(SELECT 1 FROM live_restriction x WHERE x.user_id=p.user_id AND x.room_id IN (0,l.room_id) AND x.blocked=1) AND NOT EXISTS(SELECT 1 FROM auc_merchant m WHERE m.merchant_id=? AND m.user_id=p.user_id)"+phone+" ORDER BY p.maximum DESC,p.priority_seq,p.id LIMIT 2 FOR UPDATE",aid,a.get("merchantId")) : orders.storeProxyCandidates(aid);
        if(candidates.isEmpty())return false;
        long winner=id(candidates.get(0).get("user_id"));BigDecimal cap=new BigDecimal(candidates.get(0).get("maximum").toString());
        BigDecimal price=new BigDecimal(a.get("currentPrice").toString()),step=new BigDecimal(a.get("bidIncrement").toString()),minimum=price.add(step);
        if(cap.compareTo(minimum)<0)return false;
        BigDecimal rival=candidates.size()>1?new BigDecimal(candidates.get(1).get("maximum").toString()):BigDecimal.ZERO;
        boolean leading=Objects.equals(a.get("winnerUserId"),winner);
        if(leading&&rival.compareTo(minimum)<0)return false; // Never raise a leading bid without a valid competing instruction.
        if(!leading)rival=rival.max(price);
        BigDecimal amount=cap.min(rival.add(step)).max(minimum);
        // One competitive result, not thousands of artificial bids. Equal caps favour the earlier instruction.
        place.accept(winner,amount);return true;
    }
    public void annotate(long aid,Map<String,Object> result) {
        Map<String,Object> a=orders.selectAuctionById(aid);
        if(!LiveAuctionGuard.isLive(a))return;
        result.put("status",Objects.equals(a.get("winnerUserId"),result.get("userId"))?"leading":"outbid");
        result.put("currentPrice",a.get("price"));
    }
}
