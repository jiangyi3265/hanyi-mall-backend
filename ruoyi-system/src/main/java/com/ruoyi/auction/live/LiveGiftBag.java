package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.PlatformShop;
import com.ruoyi.auction.service.PhoneVerification;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Lock order: room -> bag account -> products/orders -> funding/wallet.
 * Every purchase/send and its idempotency result commit in one transaction.
 * Bag purchases never create recipient income or contact a payment provider.
 */
@Service
public class LiveGiftBag {
    public static final String ORDER_TYPE="live_gift_bag";
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired AuctionMapper orders;
    @Autowired LiveGiftWallet wallet;
    @Autowired LiveCommerce commerce;
    @Autowired LiveAgreements agreements;
    @Autowired(required=false) PhoneVerification phones;
    public static boolean ready(LiveStore db){return db.count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('live_gift_bag_account','live_gift_bag_action','live_gift_bag_lot','live_gift_bag_delivery')")==4;}
    private void available(){live.available();require(ready(db),"我的礼包暂未开放，请稍后再试");}
    private void lock(long uid){db.update("INSERT INTO live_gift_bag_account(user_id) VALUES(?) ON DUPLICATE KEY UPDATE user_id=user_id",uid);}
    private String key(Object raw){String k=text(raw,64,true);require(k.matches("[A-Za-z0-9_-]{16,64}"),"请求编号无效");return k;}
    private void eligibility(long uid,long rid,Map<String,Object> room,Map<String,Object>b){
        live.active(room,null);live.allowed(rid,uid,"gift");
        require(uid!=id(room.get("host_user_id")),"主播不能给自己送礼");
        require(live.mediaReady(),"音视频服务暂未就绪");
        require(live.adult(uid),"请完成实名核验，并经审核确认已年满18周岁");
        require(live.business(room,"gifts_enabled"),"本场暂未开放礼物");
        // Inject collaborators directly: fields on LiveService's CGLIB proxy are not its target's injected fields.
        agreements.accept(uid,"appraisal",b.get("termsVersion"),yes(b.get("accepted")));
        if(phones!=null&&phones.enabled())require(phones.verified(uid,String.valueOf(orders.selectUserById(uid).get("phone"))),"请先完成手机号验证");
    }
    private List<Map<String,Object>> items(Object raw,boolean purchase){
        require(raw instanceof List,"请选择礼物");List<?> values=(List<?>)raw;
        require(!values.isEmpty()&&values.size()<=20,"每次请选择1至20种礼物");
        TreeMap<Long,Map<String,Object>> sorted=new TreeMap<>();int total=0;
        for(Object value:values){require(value instanceof Map,"礼物数据无效");Map<?,?> item=(Map<?,?>)value;
            long pid=id(item.get("productId"));int qty=integer(item.get("quantity"),1,purchase?999:1);total+=qty;
            require(!sorted.containsKey(pid),"礼物重复，请合并数量");
            Map<String,Object> row=map("productId",pid,"quantity",qty);if(purchase)row.put("price",money(item.get("price")).toPlainString());sorted.put(pid,row);
        }
        require(total<=999,"单次最多购买999件礼物");return new ArrayList<>(sorted.values());
    }
    private Map<String,Object> prior(long uid,String key,String kind,String fingerprint){
        Map<String,Object> old=db.one("SELECT * FROM live_gift_bag_action WHERE user_id=? AND request_key=? FOR UPDATE",uid,key);
        if(old==null)return null;
        require(kind.equals(old.get("kind"))&&fingerprint.equals(old.get("request_json")),"请求编号已用于其他操作，请查询原记录");
        return JSON.parseObject(String.valueOf(old.get("result_json")));
    }
    private long record(long uid,String key,String kind,String fingerprint,Map<String,Object> result){return db.insert("INSERT INTO live_gift_bag_action(user_id,request_key,kind,request_json,result_json) VALUES(?,?,?,?,?)",uid,key,kind,fingerprint,JSON.toJSONString(result));}
    public Map<String,Object> read(long uid,long rid){
        available();live.room(rid,false);
        LinkedHashMap<Long,Map<String,Object>> stock=new LinkedHashMap<>();
        for(Map<String,Object> lot:db.list("SELECT product_id,product_snapshot,remaining FROM live_gift_bag_lot WHERE user_id=? AND remaining>0 AND (room_id IS NULL OR room_id=?) ORDER BY id",uid,rid)){
            long pid=id(lot.get("product_id"));Map<String,Object> item=stock.get(pid);
            if(item==null){item=JSON.parseObject(String.valueOf(lot.get("product_snapshot")));item.put("quantity",0);stock.put(pid,item);}
            item.put("quantity",((Number)item.get("quantity")).longValue()+((Number)lot.get("remaining")).longValue());
        }
        return map("items",new ArrayList<>(stock.values()),"userId",uid,"roomId",rid);
    }
    public Map<String,Object> result(long uid,String request){
        available();Map<String,Object>a=db.one("SELECT result_json FROM live_gift_bag_action WHERE user_id=? AND request_key=?",uid,key(request));
        return a==null?map("found",false):map("found",true,"result",JSON.parseObject(String.valueOf(a.get("result_json"))));
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> purchase(long uid,long rid,Map<String,Object>b){
        available();String request=key(b.get("requestKey"));List<Map<String,Object>> rows=items(b.get("items"),true);
        String source=text(b.getOrDefault("source","auto"),16,true);require(Arrays.asList("auto","balance","gift_credit").contains(source),"支付余额来源无效");
        String fingerprint=JSON.toJSONString(map("roomId",rid,"source",source,"items",rows));
        Map<String,Object> room=live.room(rid,true);lock(uid);
        Map<String,Object> old=prior(uid,request,"purchase",fingerprint);if(old!=null)return old;
        eligibility(uid,rid,room,b);
        BigDecimal total=BigDecimal.ZERO;List<Map<String,Object>> products=new ArrayList<>();
        for(Map<String,Object> row:rows){long pid=id(row.get("productId"));Map<String,Object> p=db.one("SELECT * FROM live_product WHERE id=? AND enabled=1 FOR UPDATE",pid);
            require(p!=null&&"gift".equals(p.get("kind")),"礼物已下架，请重新选择");
            require(p.get("room_id")==null||rid==id(p.get("room_id")),"礼物不适用于本场");
            Map<String,Object> extra=db.one("SELECT archived,animation_url FROM live_product_extra WHERE product_id=?",pid);
            if(extra!=null){require(!yes(extra.get("archived")),"礼物已下架，请重新选择");p.put("animation_url",extra.get("animation_url"));}
            BigDecimal price=money(p.get("price"));require(price.compareTo(money(row.get("price")))==0,"礼物价格已变化，请刷新后重新确认");
            total=total.add(price.multiply(new BigDecimal(row.get("quantity").toString())));products.add(p);
        }
        money(total);
        Map<String,Object> order=map("orderNo","GB"+UUID.randomUUID().toString().replace("-",""),"userId",uid,"merchantId",PlatformShop.merchantId(orders),"orderType",ORDER_TYPE,"status","pending_payment","goodsAmount",total,"freightAmount",BigDecimal.ZERO,"discountAmount",BigDecimal.ZERO,"payAmount",total,"addressSnapshot","{}","buyerRemark","购买礼包，送出时结算；未送出的礼物保存在我的礼包");
        orders.insertOrder(order);long oid=id(order.get("orderId"));
        // Account balance has priority. Never combine funds or switch after a failed debit.
        if("auto".equals(source)){Map<String,Object> account=orders.selectUserById(uid);source=new BigDecimal(account.get("balance").toString()).compareTo(total)>=0?"balance":"gift_credit";}
        if("gift_credit".equals(source))wallet.spend(order);
        else {Map<String,Object> account=orders.lockUserBalanceById(uid);BigDecimal before=new BigDecimal(account.get("balance").toString()),after=before.subtract(total);
            require(after.signum()>=0,"账户余额不足，请充值或切换余额来源");
            require(orders.adjustUserBalance(uid,before,after,((Number)account.get("version")).intValue())==1,"余额变化，请重试原操作");
            orders.insertWalletTx(map("txNo","GIFT_BAG_"+oid,"userId",uid,"txType","payment","direction","expense","amount",total,"balanceAfter",after,"relatedType","order","relatedId",oid,"remark","购买礼包 "+order.get("orderNo")));
        }
        payment(oid,uid,total,source);
        db.update("UPDATE auc_order SET status='completed',paid_at=NOW(),completed_at=NOW(),version=version+1 WHERE order_id=?",oid);
        for(int i=0;i<rows.size();i++){Map<String,Object> row=rows.get(i),p=products.get(i);int qty=((Number)row.get("quantity")).intValue();BigDecimal price=money(p.get("price"));
            orders.insertOrderItem(map("orderId",oid,"goodsId",0L,"skuId",0L,"title",p.get("name"),"image",p.get("image"),"price",price,"quantity",qty,"totalAmount",price.multiply(BigDecimal.valueOf(qty)),"specText","我的礼包 / Gift bag","termsConfirmed",1,"tradeTerms",JSON.toJSONString(map("termsVersion",b.get("termsVersion"),"giftProductId",p.get("id")))));
            db.update("INSERT INTO live_gift_bag_lot(user_id,order_id,product_id,room_id,product_snapshot,unit_price,quantity,remaining) VALUES(?,?,?,?,?,?,?,?)",uid,oid,p.get("id"),p.get("room_id"),JSON.toJSONString(p),price,qty,qty);
        }
        Map<String,Object> result=map("requestKey",request,"kind","purchase","orderId",oid,"userId",uid,"roomId",rid,"amount",total,"source",source,"items",rows);
        record(uid,request,"purchase",fingerprint,result);return result;
    }
    private void payment(long oid,long uid,BigDecimal amount,String channel){
        String no="GB"+UUID.randomUUID().toString().replace("-","");
        orders.insertPayment(map("paymentNo",no,"orderId",oid,"userId",uid,"channel",channel,"amount",amount,"status","pending"));
        require(orders.markPaymentSuccess(no,no,channel)==1,"礼物记录状态异常");
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> send(long uid,long rid,Map<String,Object>b){
        available();String request=key(b.get("requestKey"));List<Map<String,Object>> rows=items(b.get("items"),false);
        String fingerprint=JSON.toJSONString(map("roomId",rid,"items",rows));Map<String,Object> room=live.room(rid,true);lock(uid);
        Map<String,Object> old=prior(uid,request,"send",fingerprint);if(old!=null)return old;
        eligibility(uid,rid,room,b);
        List<Map<String,Object>> delivered=new ArrayList<>();
        for(Map<String,Object> row:rows){long pid=id(row.get("productId"));
            Map<String,Object> lot=db.one("SELECT * FROM live_gift_bag_lot WHERE user_id=? AND product_id=? AND remaining>0 AND (room_id IS NULL OR room_id=?) ORDER BY id LIMIT 1 FOR UPDATE",uid,pid,rid);
            require(lot!=null,"所选礼物库存不足，请刷新我的礼包");
            Map<String,Object> purchase=orders.lockOrder(id(lot.get("order_id")),uid);
            require(purchase!=null&&ORDER_TYPE.equals(purchase.get("orderType"))&&"completed".equals(purchase.get("status")),"原礼包订单需核查，暂不可送出");
            commerce.paymentGuard.requireFulfillmentAllowed(id(lot.get("order_id")));
            wallet.requireOrderFunding(id(lot.get("order_id")),uid);
            Map<String,Object> p=JSON.parseObject(String.valueOf(lot.get("product_snapshot")));BigDecimal price=money(lot.get("unit_price"));
            require(db.update("UPDATE live_gift_bag_lot SET remaining=remaining-1 WHERE id=? AND remaining>0",lot.get("id"))==1,"礼物库存已变化");
            long eid=db.insert("INSERT INTO live_entry(room_id,user_id,kind,product_id,product_snapshot,request_key,status,priority,duration_seconds,amount,points,ranked,report_enabled) VALUES(?,?,'gift',?,?,?,'pending_payment',?,?,?,?,?,0)",rid,uid,pid,JSON.toJSONString(p),"bag_"+UUID.randomUUID(),p.get("priority"),p.get("duration_seconds"),price,p.get("points"),p.get("ranked"));
            commerce.createOrder(eid,uid,rid,"gift",p,price);
            Map<String,Object> entry=db.one("SELECT * FROM live_entry WHERE id=?",eid);long oid=id(entry.get("order_id"));
            payment(oid,uid,price,"gift_bag");
            db.update("UPDATE auc_order SET status='pending_shipment',paid_at=NOW(),version=version+1 WHERE order_id=?",oid);
            commerce.acceptPayment(entry,room);
            delivered.add(map("productId",pid,"quantity",1,"entryId",eid,"orderId",oid,"lotId",lot.get("id")));
        }
        Map<String,Object> result=map("requestKey",request,"kind","send","userId",uid,"roomId",rid,"items",delivered);
        long aid=record(uid,request,"send",fingerprint,result);
        for(Map<String,Object> item:delivered)db.update("INSERT INTO live_gift_bag_delivery(entry_id,lot_id,action_id) VALUES(?,?,?)",item.get("entryId"),item.get("lotId"),aid);
        return result;
    }
}
