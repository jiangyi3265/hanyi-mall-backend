package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.auction.live.LiveRules.*;

/** Private asynchronous service. Live-call expiry and room closure never fulfil/refund these orders. */
@Service
public class LiveImageAppraisals {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired LiveCommerce commerce;
    @Autowired LiveAgreements agreements;
    @Autowired CommerceFeatureConfig config;
    @Autowired LiveImageAppraisalSettings settings;
    @Autowired PlatformTransactionManager transactions;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(LiveImageAppraisals.class);
    static final Set<String> PAID=Set.of("review_queue","reviewing","completed");
    private static final String SELECT="SELECT e.id,e.room_id,e.user_id,e.status,e.amount,e.order_id,e.paid_at,e.ended_at,a.expert_user_id,a.urgency,a.response_seconds,a.deadline_at,a.claimed_at,r.title room_title,COALESCE(p.published_version,0) published_version FROM live_entry e JOIN live_image_appraisal a ON a.entry_id=e.id JOIN live_room r ON r.id=e.room_id LEFT JOIN live_appraisal_report p ON p.entry_id=e.id ";

    public Map<String,Object> options(long rid) {
        Map<String,Object> room=live.room(rid,false),c=config.read();
        boolean open="appraisal".equals(room.get("mode"))&&live.enabled()&&Boolean.TRUE.equals(c.get("imageAppraisalEnabled"))&&Set.of("preview","live").contains(room.get("status"));
        return map("enabled",open,"bookingAvailable","appraisal".equals(room.get("mode")) && !Set.of("cancelled","draft").contains(room.get("status")),"urgentAccepting",settings.urgentAccepting(rid,false),"unavailableReason",open?"":Set.of("preview","live").contains(room.get("status"))?"not_configured":"room_closed","normalPrice",c.get("normalPrice"),"urgentPrice",c.get("urgentPrice"),"normalResponseSeconds",86400,"urgentResponseSeconds",1800,"roomTitle",room.get("title"));
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> create(long rid,String token,Map<String,Object> b) {
        require(live.enabled(),"图文鉴宝暂未开放");long uid=live.user(token);Map<String,Object> room=live.room(rid,true);
        String key=text(b.get("requestKey"),64,true);require(key.matches("[A-Za-z0-9_-]{16,64}"),"请求标识无效");
        Map<String,Object> previous=db.one("SELECT id,room_id,kind FROM live_entry WHERE user_id=? AND request_key=? FOR UPDATE",uid,key);
        if(previous!=null){require("image".equals(previous.get("kind"))&&id(previous.get("room_id"))==rid,"请求标识已用于其他服务");return result(lockEntry(id(previous.get("id"))),uid);}
        require("appraisal".equals(room.get("mode")),"本场不是鉴宝直播间");
        Map<String,Object> c=config.read();require(Boolean.TRUE.equals(c.get("imageAppraisalEnabled")),"图文鉴宝暂未开放");
        require(Set.of("preview","live").contains(room.get("status")),"本场暂不接收新的图文鉴宝");
        long expert=id(room.get("host_user_id"));require(expert!=uid,"不能向自己购买鉴宝服务");live.allowed(rid,uid,"view");
        Map<String,Object> existing=db.one("SELECT id FROM live_entry WHERE room_id=? AND user_id=? AND kind='image' AND status IN ('draft','payment_due') ORDER BY id LIMIT 1 FOR UPDATE",rid,uid);
        if(existing!=null)return result(lockEntry(id(existing.get("id"))),uid);
        String urgency=text(b.get("urgency"),12,true);require(Set.of("normal","urgent").contains(urgency),"请选择普通或加急鉴宝");
        settings.requireUrgentAllowed(rid,urgency);
        BigDecimal amount=new BigDecimal(c.get("urgent".equals(urgency)?"urgentPrice":"normalPrice").toString());
        require(amount.compareTo(money(b.get("price")))==0,"鉴宝价格已调整，请刷新后确认");
        int seconds="urgent".equals(urgency)?1800:86400;
        Map<String,Object> product=map("name","urgent".equals(urgency)?"加急图文鉴宝":"普通图文鉴宝","image","","price",amount,"urgency",urgency,"responseSeconds",seconds,"expertUserId",expert);
        long eid=db.insert("INSERT INTO live_entry(room_id,user_id,kind,product_snapshot,request_key,status,duration_seconds,amount,ranked,report_enabled) VALUES(?,?,'image',?,?,'draft',0,?,0,1)",rid,uid,JSON.toJSONString(product),key,amount);
        db.update("INSERT INTO live_image_appraisal(entry_id,expert_user_id,urgency,response_seconds) VALUES(?,?,?,?)",eid,expert,urgency,seconds);
        live.audit(rid,"user:"+uid,"image_appraisal_draft",eid,map("urgency",urgency),"");return result(lockEntry(eid),uid);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> list(String token,String role,int page) {
        long uid=live.user(token);require(Set.of("client","expert").contains(role)&&page>0&&page<=100000,"查询参数无效");
        String filter="expert".equals(role)?"a.expert_user_id=? AND e.status IN ('review_queue','reviewing','completed')":"e.user_id=?";
        String where="WHERE e.kind='image' AND "+filter;
        return map("rows",db.list(SELECT+where+" ORDER BY CASE WHEN e.status='review_queue' THEN 0 WHEN e.status='reviewing' THEN 1 ELSE 2 END,CASE WHEN a.urgency='urgent' THEN 0 ELSE 1 END,a.deadline_at IS NULL,a.deadline_at,e.id DESC LIMIT 20 OFFSET ?",uid,(page-1)*20),"total",db.count("SELECT COUNT(*) FROM live_entry e JOIN live_image_appraisal a ON a.entry_id=e.id "+where,uid));
    }
    Map<String,Object> lock(long eid) {
        Map<String,Object> peek=db.one("SELECT room_id FROM live_entry WHERE id=? AND kind='image'",eid);require(peek!=null,"图文鉴宝记录不存在");
        live.room(id(peek.get("room_id")),true);
        return lockEntry(eid);
    }
    // Call only after the room lock. Current reads also see a concurrent idempotent creation
    // committed after this transaction's earlier authentication snapshot (MySQL REPEATABLE READ).
    private Map<String,Object> lockEntry(long eid) {
        Map<String,Object> e=db.one("SELECT * FROM live_entry WHERE id=? FOR UPDATE",eid);
        require(e!=null&&"image".equals(e.get("kind")),"图文鉴宝记录不存在");
        require(db.one("SELECT entry_id FROM live_image_appraisal WHERE entry_id=? FOR UPDATE",eid)!=null,"鉴宝资料尚未初始化");return e;
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> read(long eid,String token) {
        long uid=live.user(token);
        return result(lock(eid),uid);
    }
    private Map<String,Object> result(Map<String,Object> e,long uid) {
        long eid=id(e.get("id"));
        Map<String,Object> a=db.one("SELECT expert_user_id FROM live_image_appraisal WHERE entry_id=? FOR UPDATE",eid);
        boolean owner=id(e.get("user_id"))==uid,expert=id(a.get("expert_user_id"))==uid;
        require(owner||(expert&&PAID.contains(e.get("status"))),"无权查看本次图文鉴宝");
        reconcile(e);
        Map<String,Object> out=db.one(SELECT+"WHERE e.id=? FOR UPDATE",eid);
        out.put("urgentAccepting",settings.urgentAccepting(id(e.get("room_id")),true));
        out.put("video",db.one("SELECT revision,duration_ms,(video_bytes IS NOT NULL) present FROM live_image_appraisal_video WHERE entry_id=? FOR UPDATE",eid));
        out.put("voice",db.one("SELECT revision,duration_ms,(voice_bytes IS NOT NULL) present FROM live_image_appraisal_voice WHERE entry_id=? FOR UPDATE",eid));
        out.put("owner",owner);out.put("expert",expert);out.put("now",db.now());return out;
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> checkout(long eid,String token,Map<String,Object> b) {
        long uid=live.user(token);Map<String,Object> e=lock(eid);require(id(e.get("user_id"))==uid,"无权支付本次鉴宝");
        if(!"draft".equals(e.get("status")))return read(eid,token);
        require(Boolean.TRUE.equals(config.read().get("imageAppraisalEnabled")),"图文鉴宝暂未开放");
        Map<String,Object> room=live.room(id(e.get("room_id")),false);require("appraisal".equals(room.get("mode"))&&Set.of("preview","live").contains(room.get("status")),"本场暂不接收新的图文鉴宝");
        settings.requireUrgentAllowed(id(e.get("room_id")),String.valueOf(db.one("SELECT urgency FROM live_image_appraisal WHERE entry_id=? FOR UPDATE",eid).get("urgency")));
        require(!db.list("SELECT id FROM live_appraisal_detail_image WHERE entry_id=? FOR UPDATE",eid).isEmpty(),"请先上传至少一张藏品细节图");
        Map<String,Object> intro=db.one("SELECT introduction FROM live_appraisal_introduction WHERE entry_id=? FOR UPDATE",eid);
        require(intro!=null && !Objects.toString(intro.get("introduction"),"").isBlank(),"请填写藏品介绍");
        agreements.accept(uid,"appraisal",b.get("termsVersion"),yes(b.get("accepted")));
        commerce.createOrder(eid,uid,id(e.get("room_id")),"image",JSON.parseObject(e.get("product_snapshot").toString()),money(e.get("amount")));
        db.update("UPDATE live_entry SET status='payment_due' WHERE id=?",eid);
        live.audit(id(e.get("room_id")),"user:"+uid,"image_appraisal_checkout",eid,Collections.emptyMap(),"");return read(eid,token);
    }
    void reconcile(Map<String,Object> e) {
        if(!"payment_due".equals(e.get("status")))return;
        long eid=id(e.get("id")),oid=id(e.get("order_id"));
        Map<String,Object> order=commerce.orders.lockOrder(oid,id(e.get("user_id")));
        if("cancelled".equals(order.get("status"))){db.update("UPDATE live_entry SET status='cancelled',ended_at=CURRENT_TIMESTAMP(3) WHERE id=?",eid);return;}
        if(!"pending_shipment".equals(order.get("status")))return;
        commerce.paymentGuard.requireFulfillmentAllowed(oid);
        List<Map<String,Object>> payments=db.list("SELECT amount,paid_at FROM auc_payment WHERE order_id=? AND status='success' FOR UPDATE",oid);
        require(payments.size()==1&&payments.get(0).get("paid_at")!=null&&money(payments.get(0).get("amount")).compareTo(money(e.get("amount")))==0,"图文鉴宝收款记录待核对");
        db.update("UPDATE live_entry SET status='review_queue',paid_at=? WHERE id=?",payments.get(0).get("paid_at"),eid);
        db.update("UPDATE live_image_appraisal SET deadline_at=DATE_ADD(?,INTERVAL response_seconds SECOND) WHERE entry_id=?",payments.get(0).get("paid_at"),eid);
        live.audit(id(e.get("room_id")),"payment","image_appraisal_paid",eid,Collections.emptyMap(),"");
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> claim(long eid,String token) {
        long uid=live.user(token);Map<String,Object> e=lock(eid);
        require(db.count("SELECT COUNT(*) FROM live_image_appraisal WHERE entry_id=? AND expert_user_id=?",eid,uid)==1,"仅接单专家可操作");
        require(PAID.contains(e.get("status")),"本次鉴宝尚未到账或已取消");
        if("review_queue".equals(e.get("status"))){commerce.paymentGuard.requireFulfillmentAllowed(id(e.get("order_id")));db.update("UPDATE live_entry SET status='reviewing' WHERE id=?",eid);db.update("UPDATE live_image_appraisal SET claimed_at=CURRENT_TIMESTAMP(3) WHERE entry_id=?",eid);}
        return read(eid,token);
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> cancel(long eid,String token) {
        long uid=live.user(token);Map<String,Object> e=lock(eid);require(uid==id(e.get("user_id")),"无权取消本次鉴宝");
        reconcile(e);e=db.one("SELECT * FROM live_entry WHERE id=? FOR UPDATE",eid);
        if(Set.of("cancelled","refunding","refunded").contains(e.get("status")))return read(eid,token);
        require(Set.of("draft","payment_due","review_queue").contains(e.get("status")),"专家已接单，请通过售后处理");
        if("review_queue".equals(e.get("status"))){commerce.paymentGuard.requireFulfillmentAllowed(id(e.get("order_id")));commerce.refund(e,"客户取消未接单的图文鉴宝");}
        else if("payment_due".equals(e.get("status"))){
            // Reuse provider-aware cancellation: do not race an in-flight external payment.
            live.app.cancelOrder(token,id(e.get("order_id")));
            db.update("UPDATE live_entry SET status='cancelled',ended_at=CURRENT_TIMESTAMP(3) WHERE id=?",eid);
        }else db.update("UPDATE live_entry SET status='cancelled',ended_at=CURRENT_TIMESTAMP(3) WHERE id=?",eid);
        return read(eid,token);
    }
    @Scheduled(fixedDelay=5000)
    public void payments() {
        if(!live.enabled())return;
        for(Map<String,Object> row:db.list("SELECT e.id FROM live_entry e JOIN auc_order o ON o.order_id=e.order_id WHERE e.kind='image' AND e.status='payment_due' AND o.status IN ('pending_shipment','cancelled') ORDER BY e.id LIMIT 100")){
            long eid=id(row.get("id"));try{new TransactionTemplate(transactions).execute(s->{reconcile(lock(eid));return null;});}
            catch(Exception ex){LOG.warn("Image appraisal payment reconciliation pending for entry {} ({})",eid,ex.getClass().getSimpleName());}
        }
    }
}
