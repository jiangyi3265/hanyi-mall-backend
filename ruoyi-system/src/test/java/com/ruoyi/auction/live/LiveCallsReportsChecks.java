package com.ruoyi.auction.live;

import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import com.alibaba.fastjson2.JSON;
import static com.ruoyi.auction.live.LiveRules.*;

/** Local SQL + synthetic signed cloud messages. No TRTC, payment, or SMS calls. */
public class LiveCallsReportsChecks extends LiveFlowChecks {
    LiveMediaEvents events;
    byte[] event(int type,String user,long at){return JSON.toJSONBytes(map("EventGroupId",type<200?1:2,"EventType",type,"CallbackTs",db.now(),"EventInfo",map("RoomId",room,"EventMsTs",at,"UserId",user)));}
    String sign(byte[] data){try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(media.callbackSecret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));return Base64.getEncoder().encodeToString(mac.doFinal(data));}catch(Exception ex){throw new RuntimeException(ex);}}
    void deliver(int type,String user,long at){byte[] data=event(type,user,at);events.receive(data,"1",sign(data));}
    void check(){
        events=new LiveMediaEvents();events.db=db;events.live=live;events.config=media;events.calls=live.calls;
        long eid=id(apply(buyerToken,"free",null,null).get("id"));action(eid,"invite");
        live.connected(room,eid,hostToken);live.connected(room,eid,buyerToken);eq(entry(eid).get("status"),"invited");
        long now=db.now();String h="host_"+room,g="guest_"+eid;live.calls.issue(room,h,now-100);live.calls.issue(room,g,now-100);
        live.connection(room,eid,hostToken,true);live.connection(room,eid,buyerToken,true);
        byte[] valid=event(103,h,now);
        eq(events.authentic(valid,"1",sign(valid)),true);eq(events.authentic(valid,"2",sign(valid)),false);eq(events.authentic(valid,"1","bogus"),false);
        byte[] tamper=Arrays.copyOf(valid,valid.length+1);eq(events.authentic(tamper,"1",sign(valid)),false);
        denied(()->events.receive(valid,"2",sign(valid)));
        deliver(103,h,now);deliver(201,h,now);deliver(103,g,now);eq(entry(eid).get("status"),"invited");deliver(201,g,now);
        eq(entry(eid).get("status"),"connected");eq(live.freeUsed(buyer),1L);
        long count=db.count("SELECT COUNT(*) FROM live_media_event WHERE room_id=?",room);deliver(201,g,now);eq(db.count("SELECT COUNT(*) FROM live_media_event WHERE room_id=?",room),count);
        // A stop before the last start must not pause the active session.
        deliver(202,g,now-1);eq(live.calls.clock(eid).get("running_since_ms")!=null,true);
        db.update("UPDATE live_call_clock SET running_since_ms=?,host_seen_ms=?,guest_seen_ms=? WHERE entry_id=?",now-5000,now,now,eid);
        deliver(202,g,now);eq(live.calls.clock(eid).get("running_since_ms"),null);long consumed=live.calls.n(live.calls.clock(eid),"served_ms");eq(consumed,5000L);
        // Duplicate start at the stop timestamp cannot revive the call.
        deliver(201,g,now);eq(live.calls.clock(eid).get("running_since_ms"),null);
        live.connection(room,eid,buyerToken,true);eq(live.calls.clock(eid).get("running_since_ms"),null);
        long resumed=db.now()+1;deliver(201,g,resumed);eq(live.calls.clock(eid).get("running_since_ms")!=null,true);eq(live.freeUsed(buyer),1L);
        // Heartbeat lease expires after 12s; reconnect must not charge the gap.
        long later=db.now();db.update("UPDATE live_call_clock SET running_since_ms=?,host_seen_ms=?,guest_seen_ms=? WHERE entry_id=?",later-20000,later-15000,later-15000,eid);
        live.reconcileCall(live.room(room,true),entry(eid),later);eq(live.calls.clock(eid).get("running_since_ms"),null);eq(live.calls.n(live.calls.clock(eid),"served_ms"),consumed+17000);
        denied(()->live.connection(room,eid,otherToken,true));live.connection(room,eid,hostToken,true);live.connection(room,eid,buyerToken,true);eq(live.calls.clock(eid).get("running_since_ms")!=null,true);
        // A different guest's delayed callback cannot stop the current guest's clock.
        live.calls.issue(room,"guest_999999999",later-100);deliver(104,"guest_999999999",later);eq(live.calls.clock(eid).get("running_since_ms")!=null,true);
        // Reissued credentials also need new browser heartbeats, not just cloud events.
        long issued=db.now()+2;live.calls.issue(room,g,issued);live.calls.refresh(room,entry(eid),issued);
        deliver(103,g,issued);deliver(201,g,issued);eq(live.calls.ready(room,eid,issued),false);
        live.calls.heartbeat(eid,true,true,issued+1);live.calls.heartbeat(eid,false,true,issued+1);live.reconcileCall(live.room(room,true),entry(eid),issued+1);
        eq(live.calls.clock(eid).get("running_since_ms")!=null,true);eq(live.freeUsed(buyer),1L);
        live.connection(room,eid,buyerToken,false);eq(live.calls.clock(eid).get("running_since_ms"),null);
        long limit=((Number)entry(eid).get("duration_seconds")).longValue()*1000,ending=db.now();
        db.update("UPDATE live_call_clock SET served_ms=?,running_since_ms=?,host_seen_ms=?,guest_seen_ms=? WHERE entry_id=?",limit-500,ending-1000,ending,ending,eid);
        action(eid,"hangup");eq(entry(eid).get("status"),"completed");denied(()->live.connected(room,eid,buyerToken));
        eq(live.calls.n(live.calls.clock(eid),"served_ms"),limit);
        // Completed report entitlement, private images, draft isolation, immutable versions and optimistic locking.
        db.update("UPDATE live_entry SET report_enabled=1 WHERE id=?",eid);
        LiveAppraisals reports=new LiveAppraisals();reports.db=db;reports.live=live;
        denied(()->reports.read(eid,otherToken,false,0));
        byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=");
        long iid=reports.upload(eid,hostToken,false,"test-host",png);
        denied(()->reports.image(eid,iid,buyerToken,false));denied(()->reports.upload(eid,buyerToken,false,"buyer",png));
        Map<String,Object> item=map("title","藏品甲<script>","title_en","Item A","description","资料","description_en","Description","conclusion","仅供参考","conclusion_en","For reference","images",Arrays.asList(iid));
        Map<String,Object> document=map("title","鉴宝报告","title_en","Appraisal","expert","测试专家","summary","汇总","summary_en","Summary","items",Arrays.asList(item));
        Map<String,Object> payload=map("revision",0,"document",document,"publish",false);
        reports.save(eid,hostToken,false,"test-host",payload);eq(reports.read(eid,buyerToken,false,0).get("report"),null);
        denied(()->reports.save(eid,hostToken,false,"test-host",payload));payload.put("revision",1);payload.put("publish",true);
        denied(()->reports.save(eid,buyerToken,false,"buyer",payload));reports.save(eid,hostToken,false,"test-host",payload);
        eq(reports.read(eid,buyerToken,false,0).get("publishedVersion"),1);eq(reports.image(eid,iid,buyerToken,false).get("mime_type"),"image/png");
        payload.put("revision",2);item.put("conclusion","修订意见");reports.save(eid,hostToken,false,"test-host",payload);
        String old=JSON.toJSONString(reports.read(eid,buyerToken,false,1).get("report"));require(old.contains("仅供参考")&&!old.contains("修订意见"),"历史版本不得覆盖");
        String html=new String(reports.export(eid,1,buyerToken,false),StandardCharsets.UTF_8);require(html.contains("data:image/png;base64,")&&html.contains("&lt;script&gt;")&&!html.contains("<script>"),"下载必须自含图片且转义文本");
        denied(()->reports.read(eid,buyerToken,false,99));
        payload.put("revision",3);item.put("images",Arrays.asList(999999999L));denied(()->reports.save(eid,hostToken,false,"test-host",payload));
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=1||!args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))throw new IllegalArgumentException("Isolated local test database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveCallsReportsChecks t=new LiveCallsReportsChecks();t.setup(args[0]);t.tx.execute(s->{try{t.check();return null;}finally{s.setRollbackOnly();}});
        System.out.println("PASS: authenticated cloud events, duplicate/late events, bilateral connection, pause/resume/lease expiry, one-time quota, private multi-item report drafts/publication/version history/images and safe export (synthetic local inputs only)");
    }
}
