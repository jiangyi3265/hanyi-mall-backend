package com.ruoyi.auction.live;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.alibaba.fastjson2.JSON;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Real transactions on the isolated loopback fixture; no provider or RTC network. */
public class LiveDirectoryChecks {
 @SuppressWarnings("unchecked") public static void main(String[] args)throws Exception {
  if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback database required");
  ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
  LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
  f.tx.execute(tx->{try{
   LiveDirectory d=new LiveDirectory();d.db=f.db;d.enabled=true;f.live.directory=d;d.features=new CommerceFeatureConfig();d.features.db=f.db;d.imageSettings=new LiveImageAppraisalSettings();d.imageSettings.db=f.db;
   f.live.verify(f.other,map("status","approved","reference","synthetic-directory-check","adult",true),"fixture");
   Map<String,Object> initial=d.read();eq(((List<?>)initial.get("categories")).size(),13);
   Map<String,Object> edit=JSON.parseObject(JSON.toJSONString(initial));List<Map<String,Object>> cats=(List<Map<String,Object>>)edit.get("categories");cats.add(category("craft","手作","Craft","general",5));
   edit.put("labels",map("橱窗",map("zh","店铺商品","en","Shop products")));Map<String,Object> saved=d.save(edit,"fixture");eq(((Number)saved.get("revision")).intValue(),((Number)initial.get("revision")).intValue()+1);denied(()->d.save(edit,"fixture"));
   Map<String,Object> unsafe=JSON.parseObject(JSON.toJSONString(saved));unsafe.put("labels",map("橱窗",map("zh","<script>alert(1)</script>","en","")));denied(()->d.save(unsafe,"fixture"));
   Map<String,Object> remove=JSON.parseObject(JSON.toJSONString(saved));((List<?>)remove.get("categories")).remove(0);denied(()->d.save(remove,"fixture"));
   long general=id(f.live.saveRoom(null,map("title","分类隔离测试甲","title_en","Directory isolation A","host_user_id",f.host,"mode","general","categoryKey","craft","recommended",true),"fixture").get("id"));
   require(f.live.rooms(false,"craft","隔离测试甲").isEmpty(),"Draft leaked to directory");
   f.live.control(general,null,true,"fixture",map("action","preview"));eq(f.live.rooms(false,"craft","隔离测试甲").size(),1);eq(f.live.rooms(false,"recommended","Directory isolation A").size(),1);eq(f.live.rooms(false,"auction","隔离测试甲").size(),0);
   eq(f.live.rooms(false,"all","%' OR 1=1 --").size(),0);
   denied(()->f.live.control(general,f.hostToken,false,"fixture",map("action","hide_plaza")));
   f.live.control(general,null,true,"fixture",map("action","hide_plaza"));
   eq(f.live.rooms(false,"all","隔离测试甲").size(),0);
   eq(f.live.rooms(false,"recommended","隔离测试甲").size(),0);
   eq(f.live.rooms(true,"all","隔离测试甲").size(),1);
   eq(f.live.room(general,false).get("plazaHidden"),true);
   f.live.control(general,null,true,"fixture",map("action","show_plaza"));
   eq(f.live.rooms(false,"craft","隔离测试甲").size(),1);
   Map<String,Object> badMode=map("title","不合法","title_en","Invalid","host_user_id",f.host,"mode","auction","categoryKey","craft");denied(()->f.live.saveRoom(null,badMode,"fixture"));
   Map<String,Object> changeMode=JSON.parseObject(JSON.toJSONString(saved));for(Map<String,Object> c:(List<Map<String,Object>>)changeMode.get("categories"))if("craft".equals(c.get("key")))c.put("mode","shop");denied(()->d.save(changeMode,"fixture"));
   Map<String,Object> disable=JSON.parseObject(JSON.toJSONString(saved));for(Map<String,Object> c:(List<Map<String,Object>>)disable.get("categories"))if("craft".equals(c.get("key")))c.put("enabled",false);saved=d.save(disable,"fixture");
   eq(f.live.rooms(false,"all","隔离测试甲").size(),0);require(((List<Map<String,Object>>)d.publicConfig().get("categories")).stream().noneMatch(c->"craft".equals(c.get("key"))),"Disabled nav leaked");
   Map<String,Object> existing=f.live.room(general,false);existing.put("title","分类隔离测试甲更新");f.live.saveRoom(general,existing,"fixture");
   denied(()->f.live.saveRoom(null,map("title","新增","title_en","New","host_user_id",f.host,"mode","general","categoryKey","craft"),"fixture"));
   f.db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds,amount,connected_at,ended_at) VALUES(?,?,'free',?,'completed',60,0,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))",f.room,f.buyer,UUID.randomUUID().toString());eq(f.live.freeUsed(f.buyer),1L);
   // Common co-hosting works in shopping/auction/general, without paid appraisal products or report rights.
   for(String mode:List.of("general","auction","shop")){
    long rid=id(f.live.saveRoom(null,map("title","普通连麦 "+mode,"title_en","Common cohost "+mode,"host_user_id",f.host,"mode",mode,"free_daily_limit",0),"fixture").get("id"));f.live.control(rid,null,true,"fixture",map("action","start"));
    f.live.control(rid,null,true,"fixture",map("action","settings","free_enabled",false,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true));
    denied(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","appraisal","clearQueue",true)));eq(f.live.room(rid,false).get("mode"),mode);
    require(((List<Map<String,Object>>)f.live.view(rid,f.buyerToken,false).get("products")).stream().noneMatch(p->"tier".equals(p.get("kind"))),"Paid tiers leaked");
    denied(()->f.live.apply(rid,f.buyerToken,map("kind","paid","productId",f.tier,"price","19.90","requestKey",UUID.randomUUID().toString(),"termsVersion",TERMS_VERSION,"accepted",true)));
    Map<String,Object> body=map("kind","free","requestKey",UUID.randomUUID().toString(),"termsVersion",TERMS_VERSION,"accepted",true);long eid=id(f.live.apply(rid,f.buyerToken,body).get("id"));eq(id(f.live.apply(rid,f.buyerToken,body).get("id")),eid);
    String targetMode="auction".equals(mode)?"shop":"auction";
    denied(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode",targetMode,"clearQueue",true)));
    eq(f.db.one("SELECT status FROM live_entry WHERE id=?",eid).get("status"),"waiting");
    Map<String,Object> entry=f.db.one("SELECT * FROM live_entry WHERE id=?",eid);eq(entry.get("order_id"),null);eq(yes(entry.get("report_enabled")),false);
    denied(()->f.live.queueAction(rid,eid,f.otherToken,false,"fixture",map("action","invite")));
    f.live.queueAction(rid,eid,f.hostToken,false,"fixture",map("action","invite"));
    long now=f.db.now();for(String rtc:List.of("host_"+rid,"guest_"+eid)){f.live.calls.issue(rid,rtc,now-1);f.db.update("UPDATE live_media_peer SET present=1,video_active=1,room_event_ms=?,video_event_ms=? WHERE room_id=? AND rtc_user_id=?",now,now,rid,rtc);}
    f.live.connected(rid,eid,f.buyerToken);f.live.connected(rid,eid,f.hostToken);eq(f.db.one("SELECT status FROM live_entry WHERE id=?",eid).get("status"),"connected");
    denied(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode",targetMode)));
    denied(()->f.live.control(rid,null,true,"fixture",map("action","switch","mode","appraisal","clearQueue",true)));eq(f.live.room(rid,false).get("mode"),mode);eq(f.db.one("SELECT status FROM live_entry WHERE id=?",eid).get("status"),"connected");
    LiveAppraisals reports=new LiveAppraisals();reports.db=f.db;reports.live=f.live;reports.commerce=f.commerce;
    denied(()->reports.details(eid,f.buyerToken,false));denied(()->reports.read(eid,f.buyerToken,false,0));denied(()->reports.save(eid,null,true,"fixture",map("revision",0,"document",map())));eq(reports.list(rid,f.hostToken,1).get("total"),0L);
    f.live.queueAction(rid,eid,f.hostToken,false,"fixture",map("action","hangup"));eq(f.live.freeUsed(f.buyer),1L);denied(()->reports.read(eid,null,true,0));
    if(!"auction".equals(mode)){
     denied(()->f.live.control(rid,f.buyerToken,false,"fixture",map("action","switch","mode","auction")));
     denied(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","auction","expectedMode","appraisal")));
     Map<String,Object> switched=f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","auction","expectedMode",mode,"recommended",true,"categoryKey","craft"));
     eq(switched.get("mode"),"auction");eq(switched.get("categoryKey"),"auction");eq(switched.get("recommended"),false);
     Map<String,Object> duplicate=f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","auction","expectedMode",mode,"recommended",true));
     eq(duplicate.get("version"),switched.get("version"));eq(duplicate.get("recommended"),false);
     eq(f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","shop")).get("categoryKey"),"shop");
    }
    if("auction".equals(mode)){
     long originalRoom=f.room;f.room=rid;long lot=f.lot();f.room=originalRoom;
     for(String status:List.of("running","paused")){f.db.update("UPDATE auc_auction SET status=? WHERE auction_id=?",status,lot);denied(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","shop")));eq(f.live.room(rid,false).get("mode"),"auction");eq(f.db.one("SELECT status FROM auc_auction WHERE auction_id=?",lot).get("status"),status);}
     f.db.update("UPDATE auc_auction SET status='running',end_time=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE auction_id=?",lot);
     eq(f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","shop")).get("mode"),"shop");
     f.db.update("UPDATE auc_auction SET status='failed' WHERE auction_id=?",lot);
    }
    long gift=id(f.live.saveProduct(null,map("kind","gift","name","通用礼物","name_en","Shared gift","price","1.00","enabled",true),"fixture").get("id"));
    Map<String,Object> giftEntry=f.live.apply(rid,f.otherToken,map("kind","gift","productId",gift,"price","1.00","requestKey",UUID.randomUUID().toString(),"termsVersion",TERMS_VERSION,"accepted",true));eq(giftEntry.get("kind"),"gift");
   }
   // Expert directory contains public profile only, ordinary versus paused urgent state, and no merchant mixing.
   Map<String,Object> feature=d.features.read();feature.put("imageAppraisalEnabled",true);feature.put("normalPrice","29.01");feature.put("urgentPrice","49.01");d.features.save(feature,"fixture");
   f.db.update("INSERT INTO live_expert_profile(expert_user_id,introduction,images,revision) VALUES(?,'仅公开专家简介','[]',0) ON DUPLICATE KEY UPDATE introduction=VALUES(introduction)",f.host);
   f.db.update("INSERT INTO live_image_appraisal_settings(room_id,urgent_accepting) VALUES(?,0) ON DUPLICATE KEY UPDATE urgent_accepting=0",f.room);
   Map<String,Object> experts=d.experts(1,"本地验收场");List<Map<String,Object>> rows=(List<Map<String,Object>>)experts.get("rows");Map<String,Object> expert=rows.stream().filter(r->id(r.get("roomId"))==f.room).findFirst().orElseThrow();
   eq(((Map<?,?>)expert.get("normal")).get("enabled"),true);eq(((Map<?,?>)expert.get("urgent")).get("enabled"),false);eq(expert.get("introduction"),"仅公开专家简介");require(!expert.containsKey("host_user_id")&&!expert.containsKey("user_id"),"Private ID leaked");
   eq(((List<?>)d.experts(1,"普通连麦").get("rows")).size(),0);
   denied(()->f.live.control(f.room,f.hostToken,false,"fixture",map("action","switch","mode","shop","clearQueue",true)));eq(f.live.room(f.room,false).get("mode"),"appraisal");
   for(String status:List.of("draft","preview","live","ended","cancelled")){
    long rid=id(f.live.saveRoom(null,map("title","目录专家状态 "+status,"title_en","Expert directory status "+status,"host_user_id",f.host,"mode","appraisal"),"fixture").get("id"));f.db.update("UPDATE live_room SET status=? WHERE id=?",status,rid);
   }
   Map<String,Object> states=d.experts(1,"目录专家状态");eq(states.get("total"),2L);eq(((List<?>)states.get("rows")).size(),2);
   List<Map<String,Object>> sharedHostCards=(List<Map<String,Object>>)states.get("rows");
   long first=id(sharedHostCards.get(0).get("roomId"));
   d.setCard(first,"experts",false,"fixture");
   d.setCard(first,"experts",false,"fixture");
   Map<String,Object> remaining=d.experts(1,"目录专家状态");
   eq(remaining.get("total"),1L);
   eq(((List<Map<String,Object>>)remaining.get("rows")).get(0).get("introduction"),"仅公开专家简介");
   List<Map<String,Object>> cards=(List<Map<String,Object>>)d.manageCards("experts","目录专家状态",1).get("rows");
   require(cards.stream().anyMatch(r->id(r.get("id"))==first&&yes(r.get("hidden"))),"Removed card not restorable");
   d.setCard(first,"experts",true,"fixture");eq(d.experts(1,"目录专家状态").get("total"),2L);
   d.setCard(first,"recommended",true,"fixture");eq(d.manageCards("recommended","目录专家状态",1).get("total"),1L);
   require(d.rooms(false,"recommended","目录专家状态").stream().anyMatch(r->id(r.get("id"))==first),"Missing recommended room");
   d.setCard(first,"recommended",false,"fixture");eq(d.rooms(false,"recommended","目录专家状态").size(),0);
   f.db.update("UPDATE auc_user SET status=0 WHERE user_id=?",f.host);eq(d.experts(1,"目录专家状态").get("total"),0L);f.db.update("UPDATE auc_user SET status=1 WHERE user_id=?",f.host);
   ProxyFactory roomProxy=new ProxyFactory(f.live);
   roomProxy.setProxyTargetClass(true);
   LiveMedia preview=new LiveMedia();
   preview.live=(LiveService)roomProxy.getProxy();
   preview.presentations=f.live.presentations;
   preview.config=f.media;preview.db=f.db;preview.app=f.app;
   Map<String,Object> snapshot=preview.preview(f.room,f.hostToken);
   eq(((Map<?,?>)snapshot.get("media")).get("role"),"audience");
   Map<String,Object> presentation=f.live.presentations.read(f.room);
   require(presentation.equals(snapshot.get("presentation")),"Scheduled presentation missing from preview");
   preview.config=new LiveMediaConfiguration();
   Map<String,Object> offlinePreview=preview.preview(f.room,null);
   require(presentation.equals(offlinePreview.get("presentation")) && !offlinePreview.containsKey("media")
           && ((Number)offlinePreview.get("serverNow")).longValue()>0,"Expected public presentation without RTC credentials");
   LiveExpertBookings bookings=new LiveExpertBookings();bookings.db=f.db;bookings.live=f.live;bookings.app=f.app;
   long start=f.db.now()+3600000,end=start+1800000;
   Map<String,Object> slot=map("start",start,"end",end,"capacity",1);
   denied(()->bookings.configure(f.room,f.otherToken,slot));
   bookings.configure(f.room,f.hostToken,slot);bookings.configure(f.room,f.hostToken,slot);
   denied(()->bookings.configure(f.room,f.hostToken,map("start",start+100,"end",end+100,"capacity",2)));
   List<Map<String,Object>> slots=(List<Map<String,Object>>)bookings.schedule(f.room,null).get("slots");
   eq(slots.size(),1);long slotId=id(slots.get(0).get("id"));
   denied(()->bookings.book(f.room,slotId,null));
   bookings.configure(f.room,f.hostToken,map("paused",true));
   denied(()->bookings.book(f.room,slotId,f.buyerToken));
   bookings.configure(f.room,f.hostToken,map("paused",false));
   bookings.book(f.room,slotId,f.buyerToken);bookings.book(f.room,slotId,f.buyerToken);
   denied(()->bookings.book(f.room,slotId,f.otherToken));
   eq(((List<Map<String,Object>>)bookings.schedule(f.room,f.buyerToken).get("slots")).get(0).get("mine"),1);
   eq(((List<Map<String,Object>>)bookings.schedule(f.room,null).get("slots")).get(0).get("booked"),1);
   f.db.update("UPDATE auc_user SET real_name='林先生',nickname='藏友林',profile_intro='喜欢青瓷' WHERE user_id=?",f.buyer);
   Map<String,Object> managed=((List<Map<String,Object>>)bookings.schedule(f.room,f.hostToken).get("slots")).get(0);
   List<Map<String,Object>> attendees=(List<Map<String,Object>>)managed.get("attendees");
   eq(attendees.size(),1);eq(attendees.get(0).get("userId"),f.buyer);
   eq(attendees.get(0).get("displayName"),"林先生");eq(attendees.get(0).get("profileIntro"),"喜欢青瓷");
   eq(attendees.get(0).size(),3);
   for(String viewer:Arrays.asList(null,f.buyerToken,f.otherToken)){
       Map<String,Object> publicSlot=((List<Map<String,Object>>)bookings.schedule(f.room,viewer).get("slots")).get(0);
       require(!publicSlot.containsKey("attendees"),"预约名单仅本场专家可见");
   }
   f.db.update("UPDATE auc_user SET real_name='' WHERE user_id=?",f.buyer);
   Map<String,Object> fallback=((List<Map<String,Object>>)bookings.schedule(f.room,f.hostToken).get("slots")).get(0);
   eq(((List<Map<String,Object>>)fallback.get("attendees")).get(0).get("displayName"),"藏友林");
   System.out.println("PASS: plaza hide/restore and host permissions; expert slot ownership, overlap, pause, capacity, retry and anonymous counts");
   d.enabled=false;eq(d.experts(1,"").get("total"),0);d.enabled=true;
   System.out.println("PASS directory revision/plain text/immutable categories, room assignment and search, host mode switching with queue/running/paused guards, retries and access control, ordinary co-host lifecycle and quota/report isolation in all modes, shared gifts and expert visibility");return null;
  }finally{tx.setRollbackOnly();}});
  simultaneousPreviews(f);
  simultaneousBookings(f);
  // The standalone fixture bypasses Spring's proxy. Use the production control transaction isolation.
  f.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  simultaneousStartAndSwitch(f);
 }

 static void simultaneousPreviews(LiveFlowChecks f) {
  LiveMedia media=new LiveMedia();
  media.live=f.live;media.app=f.app;media.db=f.db;media.config=f.media;media.presentations=f.live.presentations;
  TransactionTemplate second=new TransactionTemplate(f.tx.getTransactionManager());
  second.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  f.tx.executeWithoutResult(first->{
   eq(((Map<?,?>)media.preview(f.room,f.hostToken).get("media")).get("role"),"audience");
   second.executeWithoutResult(other->{
    f.db.update("SET SESSION innodb_lock_wait_timeout=1");
    eq(((Map<?,?>)media.preview(f.room,null).get("media")).get("role"),"audience");
   });
   try{
    second.executeWithoutResult(other->f.db.one("SELECT id FROM live_room WHERE id=? FOR UPDATE NOWAIT",f.room));
    throw new AssertionError("A room writer did not wait for the open preview transaction");
   }catch(org.springframework.dao.DataAccessException e){
    Throwable cause=e.getMostSpecificCause();
    if(!(cause instanceof java.sql.SQLException)||((java.sql.SQLException)cause).getErrorCode()!=3572)throw e;
   }
  });
  f.tx.executeWithoutResult(tx->f.db.one("SELECT id FROM live_room WHERE id=? FOR UPDATE NOWAIT",f.room));
  System.out.println("PASS: concurrent preview readers share the room and a room writer waits until they finish");
 }

 static void simultaneousStartAndSwitch(LiveFlowChecks f) throws Exception {
  long rid=id(f.run(()->f.live.saveRoom(null,map("title","并发开拍验收","title_en","Concurrent start","host_user_id",f.host,"mode","auction"),"fixture")).get("id"));
  f.run(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","start")));
  long previous=f.room,lot;
  try{f.room=rid;lot=f.lot();}finally{f.room=previous;}
  ExecutorService pool=Executors.newFixedThreadPool(2);
  CyclicBarrier gate=new CyclicBarrier(2);
  try{
   Future<Boolean> switched=pool.submit(()->{
    gate.await(10,TimeUnit.SECONDS);
    try{f.run(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","shop")));return true;}
    catch(com.ruoyi.common.exception.ServiceException e){if(!e.getMessage().contains("竞拍结束后切换"))throw e;return false;}
   });
   Future<Boolean> started=pool.submit(()->{
    gate.await(10,TimeUnit.SECONDS);
    try{f.tx.executeWithoutResult(tx->f.auctions.control(rid,lot,f.hostToken,false,"fixture",map("action","start")));return true;}
    catch(com.ruoyi.common.exception.ServiceException e){if(!e.getMessage().contains("当前不是该业务场次"))throw e;return false;}
   });
   boolean didSwitch=switched.get(15,TimeUnit.SECONDS);
   eq(started.get(15,TimeUnit.SECONDS),!didSwitch);
   eq(f.live.room(rid,false).get("mode"),didSwitch?"shop":"auction");
   eq(f.db.one("SELECT status FROM auc_auction WHERE auction_id=?",lot).get("status"),didSwitch?"preview":"running");
   System.out.println("PASS: concurrent host mode switch and lot start produce one consistent outcome");
   if(didSwitch)f.run(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","auction")));
   else f.tx.executeWithoutResult(tx->f.auctions.control(rid,lot,f.hostToken,false,"fixture",map("action","fail")));
   concurrentStoreExtension(f,rid,pool);
  }finally{
   pool.shutdownNow();
   if("running".equals(f.db.one("SELECT status FROM auc_auction WHERE auction_id=?",lot).get("status")))
    f.tx.executeWithoutResult(tx->f.auctions.control(rid,lot,f.hostToken,false,"fixture",map("action","fail")));
   f.run(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","end")));
  }
 }

 static void concurrentStoreExtension(LiveFlowChecks f,long rid,ExecutorService pool) throws Exception {
  long merchant=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Extension fixture','approved')",f.host);
  long goods=LiveShopChecks.goods(f,merchant,"auction","approved");
  long storeLot=f.db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status) VALUES(?,10,10,1,0,DATE_SUB(NOW(),INTERVAL 1 HOUR),DATE_SUB(NOW(),INTERVAL 1 SECOND),'running')",goods);
  f.db.update("INSERT INTO live_room_auction_link(room_id,auction_id) VALUES(?,?)",rid,storeLot);
  CountDownLatch extended=new CountDownLatch(1),release=new CountDownLatch(1);
  Future<?> bid=pool.submit(()->f.tx.executeWithoutResult(tx->{
   f.db.update("UPDATE auc_auction SET end_time=DATE_ADD(NOW(),INTERVAL 30 SECOND) WHERE auction_id=?",storeLot);
   extended.countDown();
   try{require(release.await(10,TimeUnit.SECONDS),"Fixture release timeout");}catch(InterruptedException e){throw new AssertionError(e);}
  }));
  try{
   require(extended.await(10,TimeUnit.SECONDS),"Fixture update timeout");
   Future<?> switching=pool.submit(()->denied(()->f.run(()->f.live.control(rid,f.hostToken,false,"fixture",map("action","switch","mode","shop")))));
   try{switching.get(250,TimeUnit.MILLISECONDS);throw new AssertionError("Mode switch skipped the pending extension");}
   catch(TimeoutException expected){release.countDown();}
   bid.get(10,TimeUnit.SECONDS);switching.get(10,TimeUnit.SECONDS);
   eq(f.live.room(rid,false).get("mode"),"auction");
   System.out.println("PASS: host mode switch observes a concurrent extension on a linked store auction");
  }finally{release.countDown();f.db.update("UPDATE auc_auction SET status='failed' WHERE auction_id=?",storeLot);}
 }

 static void simultaneousBookings(LiveFlowChecks f) throws Exception {
  LiveExpertBookings bookings=new LiveExpertBookings();bookings.db=f.db;bookings.live=f.live;bookings.app=f.app;
  long start=f.db.now()+7200000;
  f.tx.executeWithoutResult(tx->bookings.configure(f.room,f.hostToken,map("start",start,"end",start+1800000,"capacity",1)));
  long slot=id(f.db.one("SELECT id FROM live_expert_slot WHERE expert_id=? AND room_id=? AND start_ms=?",f.host,f.room,start).get("id"));
  ExecutorService pool=Executors.newFixedThreadPool(2);
  CyclicBarrier gate=new CyclicBarrier(2);
  TransactionTemplate transactions=new TransactionTemplate(f.tx.getTransactionManager());
  transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  try {
   List<Future<Boolean>> attempts=new ArrayList<>();
   for(String token:List.of(f.buyerToken,f.otherToken))attempts.add(pool.submit(()->{
    gate.await(10,TimeUnit.SECONDS);
    try {transactions.executeWithoutResult(tx->bookings.book(f.room,slot,token));return true;}
    catch(com.ruoyi.common.exception.ServiceException e){if(!"此时段预约已满".equals(e.getMessage()))throw e;return false;}
   }));
   int confirmed=0;
   for(Future<Boolean> attempt:attempts)if(attempt.get(15,TimeUnit.SECONDS))confirmed++;
   eq(confirmed,1);eq(f.db.count("SELECT COUNT(*) FROM live_expert_booking WHERE slot_id=?",slot),1);
   System.out.println("PASS: concurrent requests for the last slot yield exactly one confirmation");
  }finally{
   pool.shutdownNow();
   f.tx.executeWithoutResult(tx->{f.db.update("DELETE FROM live_expert_booking WHERE slot_id=?",slot);f.db.update("DELETE FROM live_expert_slot WHERE id=?",slot);});
  }
 }
 static Map<String,Object> category(String key,String name,String en,String mode,int sort){return LiveDirectory.category(key,name,en,mode,sort);}
}
