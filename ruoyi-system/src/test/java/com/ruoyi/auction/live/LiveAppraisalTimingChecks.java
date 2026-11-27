package com.ruoyi.auction.live;

import java.util.*;
import java.util.concurrent.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import static com.ruoyi.auction.live.LiveRules.*;

/** Real isolated SQL transactions, synthetic media proof, no payment/RTC network calls. */
public class LiveAppraisalTimingChecks extends LiveFlowChecks {
    Map<String,Object> timing(){return live.appraisalTiming(live.room(room,false));}
    Map<String,Object> defaults(Object free,Object paid){return run(()->live.saveAppraisalTiming(room,hostToken,map("free_seconds",free,"paid_seconds",paid,"revision",timing().get("revision"))));}
    Map<String,Object> adjust(long eid,Object seconds){return map("action","remaining_time","remaining_seconds",seconds,"revision",live.calls.clock(eid).get("timing_revision"));}
    void adjustAs(long eid,String token,Map<String,Object> b){run(()->{live.queueAction(room,eid,token,false,"test",b);return null;});}
    Map<String,Object> request(String kind,Long product,int seconds){return map("kind",kind,"productId",product,"price","19.90","duration_seconds",seconds,"requestKey",UUID.randomUUID().toString(),"accepted",true,"termsVersion",TERMS_VERSION);}
    String financial(long eid){Map<String,Object> e=entry(eid);return JSON.toJSONString(map("amount",e.get("amount"),"duration",e.get("duration_seconds"),"product",e.get("product_snapshot"),"order",db.one("SELECT * FROM auc_order WHERE order_id=?",e.get("order_id")),"wallet",db.list("SELECT * FROM auc_wallet_tx WHERE user_id IN (?,?,?) ORDER BY tx_id",host,buyer,other)));}
    void defaultsAndSnapshots(){
        eq(timing().get("paid_seconds"),null);
        long waiting=id(apply(otherToken,"free",null,null).get("id"));
        long paid=id(apply(buyerToken,"paid",tier,"19.90").get("id"));String before=financial(paid);
        Map<String,Object> old=map("free_seconds",2,"paid_seconds",3,"revision",timing().get("revision"));
        defaults(1,999999);eq(timing().get("free_seconds"),1);eq(timing().get("paid_seconds"),999999);
        eq(entry(waiting).get("duration_seconds"),60);eq(financial(paid),before);
        denied(()->run(()->live.saveAppraisalTiming(room,hostToken,old)));
        Map<String,Object> view=live.view(room,buyerToken,false);
        @SuppressWarnings("unchecked") List<Map<String,Object>> products=(List<Map<String,Object>>)view.get("products");
        eq(products.stream().filter(p->id(p.get("id"))==tier).findFirst().get().get("duration_seconds"),999999);
        eq(db.one("SELECT duration_seconds FROM live_product WHERE id=?",tier).get("duration_seconds"),60);
        run(()->{live.queueAction(room,waiting,otherToken,false,"test",map("action","cancel"));return null;});
    }
    void permissionsAndBounds(){
        for(Object bad:Arrays.asList(0,-1,1000000,"1.5","1e3","NaN","",Long.MAX_VALUE)){
            denied(()->defaults(bad,60));denied(()->defaults(60,bad));
        }
        Map<String,Object> body=map("free_seconds",60,"paid_seconds",60,"revision",timing().get("revision"));
        for(String token:Arrays.asList("","unknown",buyerToken,otherToken))denied(()->run(()->live.saveAppraisalTiming(room,token,body)));
        db.update("UPDATE auc_user SET status=0 WHERE user_id=?",host);denied(()->run(()->live.saveAppraisalTiming(room,hostToken,body)));db.update("UPDATE auc_user SET status=1 WHERE user_id=?",host);
        long otherRoom=id(run(()->live.saveRoom(null,map("title","另一场","title_en","Other","host_user_id",other,"mode","appraisal"),"test")).get("id"));
        denied(()->run(()->live.saveAppraisalTiming(otherRoom,hostToken,body)));
        db.update("UPDATE live_room SET status='ended' WHERE id=?",room);denied(()->defaults(60,60));db.update("UPDATE live_room SET status='live',mode='auction' WHERE id=?",room);denied(()->defaults(60,60));db.update("UPDATE live_room SET mode='appraisal' WHERE id=?",room);
        defaults(999999,1);eq(timing().get("free_seconds"),999999);eq(timing().get("paid_seconds"),1);
        defaults(120,null);eq(timing().get("paid_seconds"),null);
        long previous=((Number)timing().get("revision")).longValue();
        run(()->live.saveRoom(room,map("title","本场","title_en","Session","host_user_id",host,"mode","appraisal","free_seconds",999999),"test"));eq(timing().get("revision"),previous+1);
        run(()->{live.saveSettings(map("free_enabled",true,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true,"free_seconds",1,"apply_to_rooms",true),"test");return null;});eq(timing().get("free_seconds"),1);eq(timing().get("revision"),previous+2);
    }
    void callsAndMoney(){
        // The earlier pending paid request must retain its purchased 60 seconds after payment.
        long eid=id(db.one("SELECT id FROM live_entry WHERE room_id=? AND user_id=? AND status='pending_payment'",room,buyer).get("id"));
        pay(eid,buyerToken);eq(entry(eid).get("duration_seconds"),60);action(eid,"invite");
        denied(()->adjustAs(eid,hostToken,map("action","remaining_time","remaining_seconds",60,"revision",0)));
        cloud(eid);run(()->{live.connected(room,eid,buyerToken);live.connected(room,eid,hostToken);return null;});
        eq(entry(eid).get("status"),"connected");String money=financial(eid);
        long now=db.now();db.update("UPDATE live_call_clock SET served_ms=1234,running_since_ms=?,host_seen_ms=?,guest_seen_ms=? WHERE entry_id=?",now-1000,now,now,eid);
        Map<String,Object> first=adjust(eid,999999);
        for(String token:Arrays.asList(buyerToken,otherToken,""))denied(()->adjustAs(eid,token,first));
        adjustAs(eid,hostToken,first);Map<String,Object> c=live.calls.clock(eid);
        eq(live.calls.n(c,"limit_ms")-live.calls.n(c,"served_ms"),999999000L);require(live.calls.n(c,"served_ms")>=2234,"Existing subsecond service must be preserved");
        denied(()->adjustAs(eid,hostToken,first));eq(financial(eid),money);
        for(Object bad:Arrays.asList(0,-1,1000000,"2.5","1e2"))denied(()->adjustAs(eid,hostToken,adjust(eid,bad)));
        live.connection(room,eid,buyerToken,false);long served=live.calls.n(live.calls.clock(eid),"served_ms");
        adjustAs(eid,hostToken,adjust(eid,600));c=live.calls.clock(eid);eq(c.get("running_since_ms"),null);eq(live.calls.n(c,"served_ms"),served);eq(live.calls.n(c,"limit_ms"),served+600000);
        Map<String,Object> displayed=entry(eid);live.calls.decorate(displayed,db.now()+60000);eq(displayed.get("call_remaining_ms"),600000);eq(displayed.get("call_paused"),true);
        live.connection(room,eid,hostToken,true);live.connection(room,eid,buyerToken,true);require(live.calls.clock(eid).get("running_since_ms")!=null,"Reconnect resumes clock");
        // Editing a long call must not be capped at the originally purchased 60 seconds.
        eq(financial(eid),money);
    }
    void expiry(long eid){
        live.calls.pause(eid,db.now());db.update("UPDATE live_call_clock SET served_ms=120000,host_seen_ms=0,guest_seen_ms=0 WHERE entry_id=?",eid);
        adjustAs(eid,hostToken,adjust(eid,1));eq(live.calls.n(live.calls.clock(eid),"limit_ms"),121000);
        long now=db.now();cloud(eid);live.connection(room,eid,hostToken,true);live.connection(room,eid,buyerToken,true);
        db.update("UPDATE live_call_clock SET running_since_ms=?,host_seen_ms=?,guest_seen_ms=? WHERE entry_id=?",now-2000,now,now,eid);
        denied(()->adjustAs(eid,hostToken,adjust(eid,100)));
        run(()->{live.reconcileCall(live.room(room,true),entry(eid),db.now());return null;});eq(entry(eid).get("status"),"completed");
        eq(live.calls.n(live.calls.clock(eid),"served_ms"),121000);
        denied(()->adjustAs(eid,hostToken,adjust(eid,100)));
        eq(db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+entry(eid).get("order_id")),1);
    }
    void currentCallGuards(long eid)throws Exception{
        Map<String,Object> body=adjust(eid,123);String money=financial(eid);
        long elsewhere=id(run(()->live.saveRoom(null,map("title","同主播另一场","title_en","Another room","host_user_id",host,"mode","appraisal"),"test")).get("id"));
        denied(()->run(()->{live.queueAction(elsewhere,eid,hostToken,false,"test",body);return null;}));
        db.update("UPDATE live_room SET active_entry_id=NULL WHERE id=?",room);denied(()->adjustAs(eid,hostToken,body));db.update("UPDATE live_room SET active_entry_id=? WHERE id=?",eid,room);
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch ready=new CountDownLatch(2),go=new CountDownLatch(1);List<Future<Boolean>> jobs=new ArrayList<>();
        try{for(int i=0;i<2;i++)jobs.add(pool.submit(()->{ready.countDown();go.await();try{adjustAs(eid,hostToken,body);return true;}catch(ServiceException e){require(e.getMessage().contains("时长已更新"),e.getMessage());return false;}}));require(ready.await(5,TimeUnit.SECONDS),"Workers not ready");go.countDown();int won=0;for(Future<Boolean> job:jobs)if(job.get(10,TimeUnit.SECONDS))won++;eq(won,1);}finally{pool.shutdownNow();}
        Map<String,Object> before=live.calls.clock(eid);long events=db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",room),audits=db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=?",room);
        try{run(()->{live.queueAction(room,eid,hostToken,false,"test",adjust(eid,789));throw new IllegalStateException("probe");});throw new AssertionError("Expected rollback");}catch(IllegalStateException e){eq(e.getMessage(),"probe");}
        eq(live.calls.clock(eid),before);eq(financial(eid),money);eq(db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",room),events);eq(db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=?",room),audits);
        // Restore enough remaining time for the long-service and expiry check.
        adjustAs(eid,hostToken,adjust(eid,600));
    }
    void newRequests(){
        defaults(1,999999);
        denied(()->run(()->live.apply(room,otherToken,request("paid",tier,60))));
        long eid=id(run(()->live.apply(room,otherToken,request("paid",tier,999999))).get("id"));
        eq(entry(eid).get("duration_seconds"),999999);eq(entry(eid).get("amount"),"19.90");
        eq(JSON.parseObject(String.valueOf(entry(eid).get("product_snapshot"))).getInteger("duration_seconds"),999999);
        long another=user("免费边界");String token;try{token=token(another);}catch(Exception e){throw new RuntimeException(e);}
        long free=id(run(()->live.apply(room,token,request("free",null,1))).get("id"));eq(entry(free).get("duration_seconds"),1);
    }
    void concurrentDefaults()throws Exception{
        Map<String,Object> b=map("free_seconds",100,"paid_seconds",100,"revision",timing().get("revision"));
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch ready=new CountDownLatch(2),go=new CountDownLatch(1);List<Future<Boolean>> jobs=new ArrayList<>();
        try{for(int i=0;i<2;i++)jobs.add(pool.submit(()->{ready.countDown();go.await();try{run(()->live.saveAppraisalTiming(room,hostToken,b));return true;}catch(ServiceException e){require(e.getMessage().contains("时长已更新"),e.getMessage());return false;}}));require(ready.await(5,TimeUnit.SECONDS),"Workers not ready");go.countDown();int won=0;for(Future<Boolean> job:jobs)if(job.get(10,TimeUnit.SECONDS))won++;eq(won,1);}finally{pool.shutdownNow();}
    }
    void rollback(){
        Map<String,Object> before=timing();long events=db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",room),audits=db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=?",room);
        try{run(()->{live.saveAppraisalTiming(room,hostToken,map("free_seconds",700,"paid_seconds",800,"revision",before.get("revision")));throw new IllegalStateException("probe");});throw new AssertionError("Expected rollback");}catch(IllegalStateException e){eq(e.getMessage(),"probe");}
        eq(timing(),before);eq(db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",room),events);eq(db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=?",room),audits);
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=1||!args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))throw new IllegalArgumentException("Isolated loopback test database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveAppraisalTimingChecks t=new LiveAppraisalTimingChecks();t.setup(args[0]);t.defaultsAndSnapshots();t.permissionsAndBounds();t.callsAndMoney();
        long eid=id(t.db.one("SELECT active_entry_id FROM live_room WHERE id=?",t.room).get("active_entry_id"));t.currentCallGuards(eid);t.expiry(eid);t.newRequests();t.concurrentDefaults();t.rollback();
        System.out.println("PASS: appraisal timing boundaries, host authorization, price/order snapshots, stale edits, effective clock budget, pause/resume, expiry, concurrent defaults and rollback (isolated SQL only)");
    }
}
