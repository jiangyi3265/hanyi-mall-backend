package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.auction.service.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Durable per-room work; errors in one room do not suppress another room's refunds. */
@Service
public class LiveLifecycle {
    @Autowired com.ruoyi.auction.service.WechatRefunds wechat;
    private static final Logger log=LoggerFactory.getLogger(LiveLifecycle.class);
    @Autowired LiveService live;
    @Autowired LiveStore db;
    @Autowired LiveCommerce commerce;
    @Autowired ShouqianbaGateway sqb;
    @Autowired PayPalPaymentService paypal;
    @Autowired AuctionLifecycleService auctionLifecycle;
    @Autowired AuctionAppService app;
    @Autowired PlatformTransactionManager transactions;
    <T>T tx(java.util.function.Supplier<T> work) {return new TransactionTemplate(transactions).execute(s->work.get());}
    @Scheduled(fixedDelay=500,initialDelay=10000)
    public void proxyBids() {
        if (!live.enabled()) return;
        for (Map<String,Object> pending : db.list("SELECT auction_id FROM live_proxy_response WHERE due_at<=CURRENT_TIMESTAMP(3) ORDER BY due_at,auction_id LIMIT 100")) {
            long auctionId = id(pending.get("auction_id"));
            try {
                app.respondToLiveProxy(auctionId);
            } catch (RuntimeException ex) {
                log.warn("Live auction {} proxy response needs retry: {}", auctionId, ex.getClass().getSimpleName());
            }
        }
    }
    @Scheduled(fixedDelay=1000,initialDelay=10000)
    public void tick() {
        if(!live.enabled())return;
        for(Map<String,Object> r:db.list("SELECT DISTINCT room_id FROM live_entry WHERE status IN ('pending_payment','waiting','invited','connected')"))try {advance(id(r.get("room_id")));}catch(RuntimeException ex){log.warn("Live room {} needs retry: {}",r.get("room_id"),ex.getClass().getSimpleName());}
        for(Map<String,Object> a:db.list("SELECT a.auction_id FROM auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id WHERE a.status='running' AND a.end_time<=NOW() LIMIT 100"))try{auctionLifecycle.settleAuction(id(a.get("auction_id")));}catch(RuntimeException ex){log.warn("Live auction {} settlement needs retry",a.get("auction_id"));}
    }
    public void advance(long rid) {tx(()->{
        Map<String,Object> r=live.room(rid,true);long now=db.now();
        for(Map<String,Object> e:db.list("SELECT * FROM live_entry WHERE room_id=? AND status IN ('pending_payment','waiting','invited','connected') ORDER BY id FOR UPDATE",rid)) {
            String status=e.get("status").toString();long eid=id(e.get("id"));
            if("pending_payment".equals(status)){commerce.acceptPayment(e,r);continue;}
            if(db.count("SELECT COUNT(*) FROM live_restriction WHERE user_id=? AND room_id IN (0,?) AND (blocked=1 OR cohost_banned=1)",e.get("user_id"),rid)>0) {
                if("connected".equals(status))live.finish(rid,eid,now);else live.cancelEntry(e,"连麦权限已限制，未接通退款");
                continue;
            }
            if(Arrays.asList("waiting","invited").contains(status)) {
                if(!"live".equals(r.get("status"))||(e.get("refund_due")!=null&&epoch(e.get("refund_due"))<=now)) {live.cancelEntry(e,"付款后5分钟内未接通或直播已结束");continue;}
                if("invited".equals(status)&&now-epoch(e.get("invited_at"))>=30_000) {
                    live.cancelEntry(e,"连麦邀请30秒未接通，原路退款后可重新申请");
                }
            }
            if(Arrays.asList("invited","connected").contains(status))live.reconcileCall(r,e,now);
        }
        return null;
    });}
    @Scheduled(fixedDelay=5000,initialDelay=15000)
    public void refunds() {
        if(!live.enabled())return;
        for(Map<String,Object> row:db.list("SELECT f.*,e.room_id,e.user_id FROM live_refund f JOIN live_entry e ON e.id=f.entry_id WHERE f.status='pending' AND (f.lease_until IS NULL OR f.lease_until<NOW()) AND (f.next_attempt IS NULL OR f.next_attempt<NOW()) ORDER BY f.entry_id LIMIT 30")) {
            long eid=id(row.get("entry_id"));
            boolean claim=tx(()->db.update("UPDATE live_refund SET lease_until=DATE_ADD(NOW(),INTERVAL 60 SECOND),attempts=attempts+1 WHERE entry_id=? AND status='pending' AND (lease_until IS NULL OR lease_until<NOW())",eid)==1);
            if(!claim)continue;
            try {refundRemote(row);}catch(RuntimeException ex){db.update("UPDATE live_refund SET lease_until=NULL,next_attempt=DATE_ADD(NOW(),INTERVAL 30 SECOND),last_error='原路退款结果待确认，系统将重试；请勿重复退款' WHERE entry_id=? AND status='pending'",eid);}
        }
    }
    private void refundRemote(Map<String,Object> f) {
        long eid=id(f.get("entry_id")),oid=id(f.get("order_id"));String no=f.get("payment_no").toString(),channel=f.get("channel").toString();
        boolean complete=false;
        if("shouqianba".equals(channel)) {
            Map<String,Object> p=db.one("SELECT * FROM auc_sqb_payment WHERE payment_no=?",no);
            require(p!=null&&Arrays.asList("completed","review").contains(p.get("status")),"原收款记录不可退款");
            complete=sqb.refundFull(no,p.get("expected_terminal_sn").toString(),p.get("provider_trade_no").toString(),new BigDecimal(f.get("amount").toString()),f.get("request_no").toString());
        } else if("wechat".equals(channel)) {
            complete=wechat.refundFull(no,f.get("request_no").toString(),new BigDecimal(f.get("amount").toString()));
        } else if("paypal".equals(channel)) {
            Map<String,Object> p=paypal.refund(no,f.get("reason").toString(),"live-timeout");complete="refunded".equals(p.get("status"));
        } else throw new IllegalStateException("Unsupported refund channel");
        final boolean confirmed=complete;
        tx(()->{
            live.room(id(f.get("room_id")),true);db.one("SELECT * FROM live_entry WHERE id=? FOR UPDATE",eid);
            db.one("SELECT order_id FROM auc_order WHERE order_id=? FOR UPDATE",oid);
            if(confirmed){commerce.confirmRefund(eid,oid,no);if("shouqianba".equals(channel))db.update("UPDATE auc_sqb_payment SET status='refunded',active_order_id=NULL,last_error=NULL WHERE payment_no=?",no);}
            else db.update("UPDATE live_refund SET lease_until=NULL,next_attempt=DATE_ADD(NOW(),INTERVAL 30 SECOND),last_error='支付渠道正在处理退款' WHERE entry_id=?",eid);
            return null;
        });
    }
}
