package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.auction.live.LiveRules.*;

/** A deposit, live or ordinary, is its own checkout order. Only a verified payment creates the deposit, and returning it refunds the original route. */
@Service
public class LiveDeposits {
    @Autowired com.ruoyi.auction.service.WechatRefunds wechat;
    private static final Logger log=LoggerFactory.getLogger(LiveDeposits.class);
    public static final String ORDER_TYPE="live_deposit",REFUND_OPERATOR="live-deposit";
    @Autowired LiveStore db;
    @Autowired AuctionMapper orders;
    @Autowired ShouqianbaGateway sqb;
    @Autowired PayPalPaymentService paypal;
    @Autowired PlatformTransactionManager transactions;
    private boolean storage;
    <T>T tx(java.util.function.Supplier<T> work) {return new TransactionTemplate(transactions).execute(s->work.get());}
    /** Runs inside the deposit request's transaction, which already holds the auction lock. */
    public Map<String,Object> start(long uid,Map<String,Object> auction,BigDecimal amount,Map<String,Object> accepted) {
        long aid=id(auction.get("auctionId"));
        for(Map<String,Object> open:db.list("SELECT d.order_id,o.status order_status FROM live_deposit_order d JOIN auc_order o ON o.order_id=d.order_id WHERE d.auction_id=? AND d.user_id=? AND d.status='pending' FOR UPDATE",aid,uid)) {
            if("pending_payment".equals(open.get("order_status"))) {
                db.update("UPDATE live_deposit_order SET accepted_rules=? WHERE order_id=?",JSON.toJSONString(accepted),open.get("order_id"));
                return map("orderId",open.get("order_id"),"paymentRequired",true,"amount",amount);
            }
            require(!"pending_shipment".equals(open.get("order_status")),"保证金付款正在确认，请稍后刷新");
            db.update("UPDATE live_deposit_order SET status='closed',completed_at=CURRENT_TIMESTAMP(3) WHERE order_id=?",open.get("order_id"));
        }
        Map<String,Object> goods=db.one("SELECT title,cover_image FROM auc_goods WHERE goods_id=?",auction.get("goodsId"));
        Map<String,Object> o=map("orderNo","LIVE"+UUID.randomUUID().toString().replace("-",""),"userId",uid,"merchantId",PlatformShop.merchantId(orders),"orderType",ORDER_TYPE,"status","pending_payment","goodsAmount",amount,"freightAmount",BigDecimal.ZERO,"discountAmount",BigDecimal.ZERO,"payAmount",amount,"addressSnapshot","{}","buyerRemark","竞拍保证金 #"+aid);
        orders.insertOrder(o);OrderSettlement.snapshot(orders,o);long oid=id(o.get("orderId"));
        orders.insertOrderItem(map("orderId",oid,"goodsId",0L,"skuId",0L,"title","竞拍保证金 · "+(goods==null?"拍品":goods.get("title")),"image",goods==null?null:goods.get("cover_image"),"price",amount,"quantity",1,"totalAmount",amount,"specText","竞拍保证金 / Auction deposit","termsConfirmed",1,"tradeTerms",JSON.toJSONString(map("liveAuctionId",aid))));
        db.update("INSERT INTO live_deposit_order(order_id,auction_id,user_id,amount,accepted_rules,request_no) VALUES(?,?,?,?,?,?)",oid,aid,uid,amount,JSON.toJSONString(accepted),"LD"+oid);
        return map("orderId",oid,"paymentRequired",true,"amount",amount);
    }
    /** The buyer's open payment for this lot, so the room can resume it instead of starting another. */
    public Map<String,Object> pending(long aid,long uid) {
        return db.one("SELECT d.order_id orderId,JSON_UNQUOTE(JSON_EXTRACT(d.accepted_rules,'$.sourceRoomId')) sourceRoomId,CASE WHEN o.status='pending_payment' THEN 'unpaid' ELSE 'confirming' END state FROM live_deposit_order d JOIN auc_order o ON o.order_id=d.order_id WHERE d.auction_id=? AND d.user_id=? AND d.status='pending' AND o.status IN ('pending_payment','pending_shipment') ORDER BY d.order_id DESC LIMIT 1",aid,uid);
    }
    public boolean ownsRefund(String paymentNo) {return ready()&&db.count("SELECT COUNT(*) FROM live_deposit_order WHERE payment_no=? AND status IN ('refund_pending','refunded')",paymentNo)>0;}
    /** Money must keep flowing back even if live selling has been switched off, so this only needs the table. */
    private boolean ready() {
        if(!storage)storage=db.count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='live_deposit_order'")>0;
        return storage;
    }
    @Scheduled(fixedDelay=2000,initialDelay=12000)
    public void tick() {
        if(!ready())return;
        for(Map<String,Object> row:db.list("SELECT d.order_id FROM live_deposit_order d JOIN auc_order o ON o.order_id=d.order_id WHERE d.status='pending' AND o.status<>'pending_payment' ORDER BY d.order_id LIMIT 50")) {
            try {activate(id(row.get("order_id")));}
            catch(RuntimeException ex){log.warn("Live deposit order {} activation requires retry: {}",row.get("order_id"),ex.getClass().getSimpleName());}
        }
        refunds();
    }
    void activate(long oid) {tx(()->{
        Map<String,Object> first=db.one("SELECT auction_id FROM live_deposit_order WHERE order_id=?",oid);
        Map<String,Object> a=orders.lockAuctionById(id(first.get("auction_id"))); // Auction before order, as bids and settlement do.
        Map<String,Object> d=db.one("SELECT * FROM live_deposit_order WHERE order_id=? FOR UPDATE",oid);
        if(!"pending".equals(d.get("status")))return null;
        long uid=id(d.get("user_id")),aid=id(d.get("auction_id"));
        Map<String,Object> o=orders.lockOrder(oid,uid);
        if("pending_payment".equals(o.get("status")))return null;
        if(!"pending_shipment".equals(o.get("status"))) {
            db.update("UPDATE live_deposit_order SET status='closed',completed_at=CURRENT_TIMESTAMP(3) WHERE order_id=?",oid);return null;
        }
        List<Map<String,Object>> paid=db.list("SELECT payment_no,channel,amount FROM auc_payment WHERE order_id=? AND status='success'",oid);
        BigDecimal amount=new BigDecimal(d.get("amount").toString());
        if(paid.size()!=1||new BigDecimal(paid.get(0).get("amount").toString()).compareTo(amount)!=0) {
            db.update("UPDATE live_deposit_order SET status='review',last_error='保证金实收与应收不一致，请人工核对' WHERE order_id=?",oid);return null;
        }
        db.update("UPDATE live_deposit_order SET payment_no=?,channel=? WHERE order_id=?",paid.get(0).get("payment_no"),paid.get(0).get("channel"),oid);
        // Anything that closed the lot while the buyer was paying sends the money straight back.
        boolean open=a!=null&&Arrays.asList("preview","running","paused").contains(a.get("status"))&&("paused".equals(a.get("status"))||!AuctionExtension.hasEnded(a.get("endTime"),new Date(db.now())))&&orders.selectDeposit(aid,uid)==null;
        if(!open) {
            db.update("UPDATE live_deposit_order SET status='refund_pending',reason='付款确认时拍品已结束或已有保证金，原路退回' WHERE order_id=?",oid);return null;
        }
        Map<String,Object> accepted=TradeTerms.read(d.get("accepted_rules"));accepted.put("depositOrderId",oid);
        Map<String,Object> deposit=map("auctionId",aid,"userId",uid,"amount",amount,"acceptedRules",JSON.toJSONString(accepted));
        orders.insertDeposit(deposit);
        db.update("UPDATE live_deposit_order SET status='held',deposit_id=?,accepted_rules=? WHERE order_id=?",deposit.get("depositId"),deposit.get("acceptedRules"),oid);
        db.update("UPDATE live_room r JOIN live_lot l ON l.room_id=r.id SET r.version=r.version+1 WHERE l.auction_id=?",aid);
        return null;
    });}
    void refunds() {
        for(Map<String,Object> row:db.list("SELECT * FROM live_deposit_order WHERE status='refund_pending' AND (lease_until IS NULL OR lease_until<NOW()) AND (next_attempt IS NULL OR next_attempt<NOW()) ORDER BY order_id LIMIT 30")) {
            long oid=id(row.get("order_id"));
            boolean claim=tx(()->db.update("UPDATE live_deposit_order SET lease_until=DATE_ADD(NOW(),INTERVAL 60 SECOND),attempts=attempts+1 WHERE order_id=? AND status='refund_pending' AND (lease_until IS NULL OR lease_until<NOW())",oid)==1);
            if(!claim)continue;
            // A refund that is not confirmed stays open and is retried with the same request number, never re-created.
            try {refund(row);}catch(RuntimeException ex){retry(oid,"原路退款结果待确认，系统将重试；请勿重复退款");}
        }
    }
    private void retry(long oid,String message) {db.update("UPDATE live_deposit_order SET lease_until=NULL,next_attempt=DATE_ADD(NOW(),INTERVAL LEAST(30*attempts,1800) SECOND),last_error=? WHERE order_id=? AND status='refund_pending'",message,oid);}
    private void refund(Map<String,Object> d) {
        long oid=id(d.get("order_id"));String channel=String.valueOf(d.get("channel")),no=String.valueOf(d.get("payment_no"));
        BigDecimal amount=new BigDecimal(d.get("amount").toString());
        boolean confirmed;
        if("balance".equals(channel)) {
            tx(()->{Map<String,Object> order=orders.lockOrder(oid,id(d.get("user_id")));
                if(db.one("SELECT status FROM live_deposit_order WHERE order_id=? FOR UPDATE",oid).get("status").equals("refunded"))return null;
                require("pending_shipment".equals(order.get("status")),"保证金订单状态异常，未退回余额");
                long uid=id(d.get("user_id"));Map<String,Object> u=orders.lockUserBalanceById(uid);
                BigDecimal before=new BigDecimal(u.get("balance").toString()),after=before.add(amount);
                require(orders.adjustUserBalance(uid,before,after,((Number)u.get("version")).intValue())==1,"余额退款冲突");
                orders.insertWalletTx(map("txNo","LIVE_DEPOSIT_REFUND_"+oid,"userId",uid,"txType","refund","direction","income","amount",amount,"balanceAfter",after,"relatedType","order","relatedId",oid,"remark",d.get("reason")));
                confirm(oid,no,channel);return null;});
            return;
        }
        if("shouqianba".equals(channel)) {
            Map<String,Object> p=db.one("SELECT * FROM auc_sqb_payment WHERE payment_no=?",no);
            require(p!=null&&Arrays.asList("completed","review").contains(p.get("status")),"原收款记录不可退款");
            confirmed=sqb.refundFull(no,p.get("expected_terminal_sn").toString(),p.get("provider_trade_no").toString(),amount,d.get("request_no").toString());
        } else if("wechat".equals(channel)) {
            confirmed=wechat.refundFull(no,d.get("request_no").toString(),amount);
        } else if("paypal".equals(channel)) {
            confirmed="refunded".equals(paypal.refund(no,String.valueOf(d.get("reason")),REFUND_OPERATOR).get("status"));
        } else throw new IllegalStateException("Unsupported refund channel");
        if(!confirmed){retry(oid,"支付渠道正在处理退款");return;}
        tx(()->{orders.lockOrder(oid,id(d.get("user_id")));db.one("SELECT order_id FROM live_deposit_order WHERE order_id=? FOR UPDATE",oid);confirm(oid,no,channel);return null;});
    }
    private void confirm(long oid,String no,String channel) {
        db.update("UPDATE auc_order SET status='refunded',version=version+1 WHERE order_id=? AND status IN ('pending_shipment','refunding')",oid);
        db.update("UPDATE auc_payment SET status='refunded' WHERE payment_no=? AND status='success'",no);
        orders.cancelOrderSettlement(oid);
        if("shouqianba".equals(channel))db.update("UPDATE auc_sqb_payment SET status='refunded',active_order_id=NULL,last_error=NULL WHERE payment_no=?",no);
        db.update("UPDATE live_deposit_order SET status='refunded',completed_at=CURRENT_TIMESTAMP(3),lease_until=NULL,last_error=NULL WHERE order_id=?",oid);
    }
}
