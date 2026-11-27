package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import static com.ruoyi.auction.live.LiveRules.*;

/** Existing checkout collects money. Only verified server payment ledger entries unlock service. */
@Service
public class LiveCommerce {
    private static final byte[] FALLBACK_SENDER_SECRET=randomSecret();
    @Autowired LiveStore db;
    @Autowired AuctionMapper orders;
    @Autowired PayPalOrderGuard paymentGuard;
    @Autowired(required=false) LiveGiftWallet creditWallet;
    @Value("${live.enabled:false}") boolean enabled;
    @Value("${token.secret:}") String senderSecret;
    private static byte[] randomSecret() {byte[] b=new byte[32];new SecureRandom().nextBytes(b);return b;}
    /** Room-scoped opaque sender tag for lightweight combo grouping; never reveals user_id. */
    String senderKey(long roomId,long userId) {
        byte[] key=senderSecret!=null&&!senderSecret.isEmpty()?senderSecret.getBytes(StandardCharsets.UTF_8):FALLBACK_SENDER_SECRET;
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key,"HmacSHA256"));
            byte[] digest=mac.doFinal(("live-gift-sender:v1:"+roomId+":"+userId).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder(18);
            hex.append("s_");
            for(int i=0;i<8;i++)hex.append(String.format(Locale.ROOT,"%02x",digest[i]&255));
            return hex.toString();
        } catch(Exception ex) {throw new IllegalStateException(ex);}
    }
    public static boolean liveOrder(Object type) {return Arrays.asList("live_appraisal","live_gift",LiveDeposits.ORDER_TYPE,LiveGiftWallet.ORDER_TYPE,LiveGiftBag.ORDER_TYPE).contains(type);}
    public boolean ownsRefund(String paymentNo) {return enabled&&db.count("SELECT COUNT(*) FROM live_refund WHERE payment_no=?",paymentNo)>0;}
    void createOrder(long eid,long uid,long rid,String kind,Map<String,Object> p,BigDecimal amount) {
        Map<String,Object> o=map("orderNo","LIVE"+UUID.randomUUID().toString().replace("-",""),"userId",uid,"merchantId",PlatformShop.merchantId(orders),"orderType","gift".equals(kind)?"live_gift":"live_appraisal","status","pending_payment","goodsAmount",amount,"freightAmount",BigDecimal.ZERO,"discountAmount",BigDecimal.ZERO,"payAmount",amount,"addressSnapshot","{}","buyerRemark","直播服务 #"+rid+" / "+TERMS_VERSION);
        orders.insertOrder(o);new LiveIncome(db).snapshot(o,eid,rid,kind);
        orders.insertOrderItem(map("orderId",o.get("orderId"),"goodsId",0L,"skuId",0L,"title",p.get("name"),"image",p.get("image"),"price",amount,"quantity",1,"totalAmount",amount,"specText","直播服务 / Live service","termsConfirmed",1,"tradeTerms",JSON.toJSONString(map("liveEntryId",eid,"termsVersion",TERMS_VERSION))));
        db.update("UPDATE live_entry SET order_id=? WHERE id=?",o.get("orderId"),eid);
    }
    void acceptPayment(Map<String,Object> e,Map<String,Object> room) {
        long oid=id(e.get("order_id")),eid=id(e.get("id"));
        Map<String,Object> order=orders.lockOrder(oid,id(e.get("user_id")));
        if("cancelled".equals(order.get("status"))){db.update("UPDATE live_entry SET status='cancelled',ended_at=CURRENT_TIMESTAMP(3) WHERE id=?",eid);return;}
        if(!"pending_shipment".equals(order.get("status")))return;
        paymentGuard.requireFulfillmentAllowed(oid);
        Map<String,Object> p=db.one("SELECT * FROM auc_payment WHERE order_id=? AND status='success' ORDER BY payment_id",oid);
        require(p!=null&&new BigDecimal(p.get("amount").toString()).compareTo(new BigDecimal(e.get("amount").toString()))==0,"直播订单实收金额异常");
        require(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=? AND status='success'",oid)==1,"直播订单有多笔收款，需核对");
        boolean gift="gift".equals(e.get("kind"));
        db.update("UPDATE live_entry SET status=?,paid_at=?,refund_due=DATE_ADD(?,INTERVAL 5 MINUTE) WHERE id=?",gift?"completed":"waiting",p.get("paid_at"),p.get("paid_at"),eid);
        Map<String,Object> paid=db.one("SELECT * FROM live_entry WHERE id=?",eid);
        if(!"live".equals(room.get("status"))||(!gift&&!"appraisal".equals(room.get("mode")))) {refund(paid,"支付成功时直播已结束或不在鉴宝场次");return;}
        if(gift) {
            db.update("UPDATE live_entry SET ended_at=CURRENT_TIMESTAMP(3) WHERE id=?",eid);complete(paid);
            Map<String,Object> product=JSON.parseObject(e.get("product_snapshot").toString());
            long roomId=id(e.get("room_id")),senderUid=id(e.get("user_id"));
            Map<String,Object> user=orders.selectUserById(senderUid);
            Map<String,Object> payload=map("nickname",mask(user.get("nickname")),"name",product.get("name"),"name_en",product.get("name_en"),"image",product.get("image"),"effect",product.get("effect"),"seconds",product.get("effect_seconds"));
            payload.put("animation_url",product.get("animation_url"));payload.put("level",product.get("priority"));
            payload.put("entryId",eid);payload.put("orderId",oid);
            payload.put("senderKey",senderKey(roomId,senderUid));
            payload.put("memberLevel",LiveGiftMembership.level(LiveGiftMembership.points(db,roomId,senderUid)));
            db.insert("INSERT INTO live_event(room_id,kind,payload) VALUES(?,'gift',?)",roomId,JSON.toJSONString(payload));
            payload.remove("memberLevel"); // Honours belong to the source room only.
            payload.remove("senderKey"); // Opaque sender tag stays scoped to the source room.
            if(yes(product.get("broadcast")))for(Map<String,Object> other:db.list("SELECT id FROM live_room WHERE status='live' AND id<>?",e.get("room_id")))db.insert("INSERT INTO live_event(room_id,kind,payload) VALUES(?,'gift',?)",other.get("id"),JSON.toJSONString(payload));
            if(yes(product.get("broadcast")))db.update("UPDATE live_room SET version=version+1 WHERE status='live' AND id<>?",e.get("room_id"));
        }
        db.update("UPDATE live_room SET version=version+1 WHERE id=?",e.get("room_id"));
    }
    void complete(Map<String,Object> e) {
        if(e.get("order_id")==null)return;
        long oid=id(e.get("order_id"));Map<String,Object> o=orders.lockOrder(oid,id(e.get("user_id")));
        if("completed".equals(o.get("status")))return;
        require("pending_shipment".equals(o.get("status")),"直播订单付款状态异常，未结算");
        paymentGuard.requireFulfillmentAllowed(oid);
        require(orders.updateOrderStatus(oid,"pending_shipment","completed","completed_at",((Number)o.get("version")).intValue())==1,"直播订单状态冲突");
        new LiveIncome(db).receive(orders,o);
    }
    void refund(Map<String,Object> e,String reason) {
        long eid=id(e.get("id")),oid=id(e.get("order_id"));
        require(!"connected".equals(e.get("status")),"已经接通的订单须经售后核验");
        Map<String,Object> o=orders.lockOrder(oid,id(e.get("user_id")));
        Map<String,Object> existing=db.one("SELECT * FROM live_refund WHERE entry_id=?",eid);if(existing!=null)return;
        require("pending_shipment".equals(o.get("status")),"订单尚未确认到账，不能退款");
        Map<String,Object> p=db.one("SELECT * FROM auc_payment WHERE order_id=? AND status='success' ORDER BY payment_id LIMIT 1",oid);
        require(p!=null,"付款账本缺失");require(new BigDecimal(p.get("amount").toString()).compareTo(new BigDecimal(e.get("amount").toString()))==0,"退款金额不一致");
        db.update("INSERT INTO live_refund(entry_id,order_id,payment_no,channel,amount,request_no,reason) VALUES(?,?,?,?,?,?,?)",eid,oid,p.get("payment_no"),p.get("channel"),p.get("amount"),"LR"+eid,reason);
        db.update("UPDATE live_entry SET status='refunding',ended_at=CURRENT_TIMESTAMP(3) WHERE id=?",eid);
        if("balance".equals(p.get("channel"))) {
            long uid=id(e.get("user_id"));Map<String,Object> u=orders.lockUserBalanceById(uid);
            BigDecimal before=new BigDecimal(u.get("balance").toString()),after=before.add(new BigDecimal(p.get("amount").toString()));
            require(orders.adjustUserBalance(uid,before,after,((Number)u.get("version")).intValue())==1,"余额退款冲突");
            orders.insertWalletTx(map("txNo","LIVE_REFUND_"+eid,"userId",uid,"txType","refund","direction","income","amount",p.get("amount"),"balanceAfter",after,"relatedType","order","relatedId",oid,"remark",reason));
            confirmRefund(eid,oid,p.get("payment_no").toString());
        }
        else if(LiveGiftWallet.CHANNEL.equals(p.get("channel"))){
            require(creditWallet!=null,"充值余额退款服务不可用");
            creditWallet.restore(oid,id(e.get("user_id")),new BigDecimal(p.get("amount").toString()),reason);
            confirmRefund(eid,oid,p.get("payment_no").toString());
        }
    }
    void confirmRefund(long eid,long oid,String no) {
        db.update("UPDATE auc_order SET status='refunded',version=version+1 WHERE order_id=? AND status IN ('pending_shipment','refunding')",oid);
        db.update("UPDATE auc_payment SET status='refunded' WHERE payment_no=? AND status='success'",no);
        orders.cancelOrderSettlement(oid);
        db.update("UPDATE live_entry SET status='refunded' WHERE id=? AND status='refunding'",eid);
        db.update("UPDATE live_refund SET status='completed',completed_at=CURRENT_TIMESTAMP(3),lease_until=NULL,last_error=NULL WHERE entry_id=?",eid);
    }
}
