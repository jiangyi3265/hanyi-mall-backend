package com.ruoyi.auction.live;

import java.util.*;
import java.util.concurrent.*;
import java.math.BigDecimal;
import java.lang.reflect.Field;
import java.security.MessageDigest;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import com.ruoyi.auction.mapper.*;
import com.ruoyi.auction.service.*;
import com.alibaba.fastjson2.JSON;
import static com.ruoyi.auction.live.LiveRules.*;

/** Explicit, isolated MySQL integration checks. Never run against a delivery or production database.
 * Creates synthetic records, no network payment/RTC calls. Requires baseline + migration + bootstrap.
 */
public class LiveFlowChecks {
    LiveStore db;AuctionMapper mapper;TransactionTemplate tx;LiveService live;LiveCommerce commerce;
    AuctionAppService app;LiveDeposits deposits;LiveLifecycle lifecycle;LiveAuctionService auctions;AuctionLifecycleService settlement;LiveRelist relist;
    LiveMediaConfiguration media;long host,buyer,other,room,tier;String hostToken,buyerToken,otherToken;
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Only the isolated hanyi_live_test database on loopback:33628 is permitted");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        eq(extendedEnd(105000,100999),110000L);
        eq(extendedEnd(120000,100999),120000L);
        eq(extendedEnd(100000,100999),100000L);
        LiveFlowChecks test=new LiveFlowChecks();test.setup(args[0]);test.appraisals();test.operations();test.auctions();test.deposits();test.ordinaryDeposits();test.overseasFreight();
        System.out.println("PASS: real MySQL transactions, duplicate request/payment protection, queue priority, two-sided connection, free quota, timeout/cancel refunds, gift ledger settlement, KYC/bans, concurrent bids, ten-second extension, pause, hammer, settlement room push, deposit offset, default forfeiture, repeat-safe relisting, deposits with an overseas delivery number, deposit release for lots unstarted at session end, adult-only gifts, gifts under a co-host ban, platform defaults, switching and clearing the queue, invitation deadlines, short-name masking, the live-lot start guard and checkout deposits refunded by the original route, ordinary auction deposits paid by checkout with legacy auctions left on frozen balance, partial forfeiture flagged for finance, and overseas freight charged once from the quoted snapshot");
    }
    static void set(Object o,String name,Object value)throws Exception {Class<?> c=o.getClass();while(c!=null){try{Field f=c.getDeclaredField(name);f.setAccessible(true);f.set(o,value);return;}catch(NoSuchFieldException missing){c=c.getSuperclass();}}throw new AssertionError(name);}
    <T>T run(java.util.function.Supplier<T> action){return tx.execute(status->action.get());}
    static void eq(Object a,Object b){if(!String.valueOf(a).equals(String.valueOf(b)))throw new AssertionError(a+" != "+b);}
    static void denied(Runnable action){try{action.run();}catch(com.ruoyi.common.exception.ServiceException expected){return;}throw new AssertionError("Expected rejection");}
    Map<String,Object> entry(long eid){return db.one("SELECT * FROM live_entry WHERE id=?",eid);}
    String token(long uid)throws Exception {String token="live-test-"+UUID.randomUUID();StringBuilder hash=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(token.getBytes("UTF-8")))hash.append(String.format("%02x",b));db.update("INSERT INTO auc_user_token(user_id,token_hash,device,expires_at) VALUES(?,?,'test',DATE_ADD(NOW(),INTERVAL 1 DAY))",uid,hash.toString());return token;}
    long user(String name){return db.insert("INSERT INTO auc_user(phone,password_hash,nickname,balance) VALUES(?,'disabled-test-login',?,10000)","test:"+UUID.randomUUID().toString().substring(0,14),name);}
    void setup(String url)throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        DriverManagerDataSource source=new DriverManagerDataSource(url,"root","");source.setDriverClassName("com.mysql.cj.jdbc.Driver");db=new LiveStore(source);
        SqlSessionFactoryBean factory=new SqlSessionFactoryBean();factory.setDataSource(source);factory.setMapperLocations(new ClassPathResource("mapper/auction/AuctionMapper.xml"),new ClassPathResource("mapper/auction/PayPalMapper.xml"));
        SqlSessionTemplate session=new SqlSessionTemplate(factory.getObject());mapper=session.getMapper(AuctionMapper.class);
        DataSourceTransactionManager manager=new DataSourceTransactionManager(source);tx=new TransactionTemplate(manager);
        PayPalOrderGuard guard=new PayPalOrderGuard();set(guard,"mapper",session.getMapper(PayPalMapper.class));
        app=new AuctionAppService();set(app,"mapper",mapper);set(app,"paypalGuard",guard);set(app,"liveStore",db);set(app,"shopFunds",new ShopFunds(db,tx));
        LiveAuctionGuard liveGuard=new LiveAuctionGuard();liveGuard.db=db;liveGuard.enabled=true;set(app,"liveAuctionGuard",liveGuard);
        commerce=new LiveCommerce();commerce.db=db;commerce.orders=mapper;commerce.enabled=true;commerce.paymentGuard=guard;
        media=new LiveMediaConfiguration();media.appId=1;media.sdkSecret="test-only";media.secretId="test-only";media.secretKey="test-only";media.callbackSecret="LocalOnlyCallbackKey2026";
        live=new LiveService();live.db=db;live.app=app;live.orders=mapper;live.commerce=commerce;live.media=media;set(live,"enabled",true);
        live.calls=new LiveCallClock();live.calls.db=db;
        live.presentations=new LivePresentation();live.presentations.db=db;live.presentations.app=app;live.presentations.enabled=true;live.presentations.media=new LiveGiftMediaUpload();
        live.decorations=new LiveRoomDecoration();live.decorations.db=db;live.decorations.app=app;live.decorations.enabled=true;
        run(()->{live.saveSettings(map("free_enabled",true,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true),"test");return null;});
        deposits=new LiveDeposits();deposits.db=db;deposits.orders=mapper;deposits.transactions=manager;set(app,"liveDeposits",deposits);
        lifecycle=new LiveLifecycle();lifecycle.live=live;lifecycle.db=db;lifecycle.commerce=commerce;lifecycle.transactions=manager;
        auctions=new LiveAuctionService();auctions.db=db;auctions.orders=mapper;auctions.live=live;
        settlement=new AuctionLifecycleService();set(settlement,"mapper",mapper);set(settlement,"paypalGuard",guard);set(settlement,"liveAuctionGuard",liveGuard);
        relist=new LiveRelist();relist.db=db;relist.live=live;relist.transactions=manager;
        host=user("测试主播");buyer=user("测试甲");other=user("测试乙");hostToken=token(host);buyerToken=token(buyer);otherToken=token(other);
        // This fixture verifies a one-call allowance. Reused test databases may
        // retain different platform defaults from configuration/UI checks.
        room=id(run(()->live.saveRoom(null,map("title","本地验收场","title_en","Local acceptance session","host_user_id",host,"mode","appraisal","free_daily_limit",1,"free_seconds",60),"test")).get("id"));
        denied(()->run(()->live.control(room,null,true,"test",map("action","start"))));media.reviewed=true;
        run(()->live.control(room,null,true,"test",map("action","start")));
        run(()->live.control(room,null,true,"test",map("action","settings","free_enabled",true,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true)));
        tier=id(run(()->live.saveProduct(null,map("kind","tier","name","口头鉴宝","name_en","Appraisal","price","19.90","priority",2,"duration_seconds",60,"enabled",true),"test")).get("id"));
    }
    Map<String,Object> apply(String token,String kind,Long product,String price){return run(()->live.apply(room,token,map("kind",kind,"productId",product,"price",price,"requestKey",UUID.randomUUID().toString(),"termsVersion",TERMS_VERSION,"accepted",true)));}
    void action(long eid,String action){run(()->{live.queueAction(room,eid,null,true,"test",map("action",action));return null;});}
    void cloud(long eid){run(()->{long now=db.now();for(String user:Arrays.asList("host_"+room,"guest_"+eid)){live.calls.issue(room,user,now-1);db.update("UPDATE live_media_peer SET present=1,video_active=1,room_event_ms=?,video_event_ms=? WHERE room_id=? AND rtc_user_id=?",now,now,room,user);}return null;});}
    void pay(long eid,String token){run(()->app.createPayment(token,id(entry(eid).get("order_id")),map("channel","balance")));lifecycle.advance(room);}
    void appraisals()throws Exception {
        denied(()->apply("","free",null,null));denied(()->apply(buyerToken,"paid",tier,"0.01"));
        long free=id(apply(otherToken,"free",null,null).get("id"));
        String key=UUID.randomUUID().toString();Map<String,Object> request=map("kind","paid","productId",tier,"price","19.90","requestKey",key,"termsVersion",TERMS_VERSION,"accepted",true);
        long paid=id(run(()->live.apply(room,buyerToken,request)).get("id"));eq(id(run(()->live.apply(room,buyerToken,request)).get("id")),paid);
        pay(paid,buyerToken);eq(entry(paid).get("status"),"waiting");denied(()->pay(paid,buyerToken));denied(()->action(free,"invite"));
        action(paid,"invite");cloud(paid);run(()->{live.connected(room,paid,buyerToken);return null;});eq(entry(paid).get("status"),"invited");
        run(()->{live.connected(room,paid,hostToken);return null;});eq(entry(paid).get("status"),"connected");
        action(paid,"mute");eq(yes(entry(paid).get("host_muted")),true);action(paid,"mute");eq(yes(entry(paid).get("host_muted")),false);
        denied(()->run(()->{live.queueAction(room,paid,buyerToken,false,"test",map("action","cancel"));return null;}));
        PayPalOrderGuard actualGuard=commerce.paymentGuard;
        commerce.paymentGuard=new PayPalOrderGuard(){@Override public void requireFulfillmentAllowed(Long oid){throw new com.ruoyi.common.exception.ServiceException("Simulated payment review");}};
        denied(()->action(paid,"hangup"));eq(entry(paid).get("status"),"connected");eq(db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+entry(paid).get("order_id")),0L);commerce.paymentGuard=actualGuard;
        action(paid,"hangup");eq(entry(paid).get("status"),"completed");eq(db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+entry(paid).get("order_id")),1L);
        action(free,"invite");cloud(free);run(()->{live.connected(room,free,otherToken);live.connected(room,free,hostToken);return null;});action(free,"hangup");eq(live.freeUsed(other),1L);denied(()->apply(otherToken,"free",null,null));
        BigDecimal before=(BigDecimal)db.one("SELECT balance FROM auc_user WHERE user_id=?",buyer).get("balance");
        long timeout=id(apply(buyerToken,"paid",tier,"19.90").get("id"));pay(timeout,buyerToken);
        db.update("UPDATE live_entry SET refund_due=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE id=?",timeout);lifecycle.advance(room);lifecycle.advance(room);
        eq(entry(timeout).get("status"),"refunded");eq(db.one("SELECT balance FROM auc_user WHERE user_id=?",buyer).get("balance"),before);eq(db.count("SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_no=?","LIVE_REFUND_"+timeout),1L);
        long gift=id(run(()->live.saveProduct(null,map("kind","gift","name","点赞","name_en","Like","price","1.00","enabled",true),"test")).get("id"));
        // Minor protection: gifts need an approved identity with the reviewer's adult confirmation.
        denied(()->apply(buyerToken,"gift",gift,"1.00"));
        run(()->{live.verify(buyer,map("status","approved","reference","local-test"),"test");return null;});denied(()->apply(buyerToken,"gift",gift,"1.00"));
        run(()->{live.verify(buyer,map("status","approved","reference","local-test","adult",true),"test");return null;});
        long ge=id(apply(buyerToken,"gift",gift,"1.00").get("id"));pay(ge,buyerToken);lifecycle.advance(room);eq(entry(ge).get("status"),"completed");eq(db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+entry(ge).get("order_id")),1L);
        run(()->{live.restrict(room,null,true,"test",map("userId",buyer,"cohost_banned",true,"reason","测试限制"));return null;});denied(()->apply(buyerToken,"paid",tier,"19.90"));
        // A co-host ban keeps the user off stage but still lets them send gifts; a participation block stops both.
        long bannedGift=id(apply(buyerToken,"gift",gift,"1.00").get("id"));pay(bannedGift,buyerToken);eq(entry(bannedGift).get("status"),"completed");
        run(()->{live.restrict(room,null,true,"test",map("userId",buyer,"blocked",true,"reason","测试限制参与"));return null;});denied(()->apply(buyerToken,"gift",gift,"1.00"));
        run(()->{live.restrict(room,null,true,"test",map("userId",buyer,"reason","解除测试限制"));return null;});
        edgeCases();mediaPermissions();remoteRefund("shouqianba");remoteRefund("paypal");
        long late=id(apply(buyerToken,"paid",tier,"19.90").get("id"));
        run(()->live.control(room,null,true,"test",map("action","end")));
        pay(late,buyerToken);eq(entry(late).get("status"),"refunded");
    }
    @SuppressWarnings("unchecked")
    void operations()throws Exception {
        Map<String,Object> switches=map("free_enabled",true,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true);
        // Platform defaults: new sessions inherit them, omitted fields keep them, and they reach open sessions only on request.
        Map<String,Object> defaults=new HashMap<>(switches);defaults.put("free_daily_limit",3);defaults.put("free_seconds",45);
        run(()->{live.saveSettings(defaults,"test");return null;});
        long ops=id(run(()->live.saveRoom(null,map("title","运营检查","title_en","Operations check","host_user_id",host,"mode","appraisal"),"test")).get("id"));
        eq(db.one("SELECT free_daily_limit FROM live_room WHERE id=?",ops).get("free_daily_limit"),3);eq(db.one("SELECT free_seconds FROM live_room WHERE id=?",ops).get("free_seconds"),45);
        run(()->{live.saveSettings(switches,"test");return null;});eq(live.settings().get("free_seconds"),45);
        Map<String,Object> applied=new HashMap<>(switches);applied.put("free_daily_limit",1);applied.put("free_seconds",60);applied.put("apply_to_rooms",true);
        run(()->{live.saveSettings(applied,"test");return null;});eq(db.one("SELECT free_seconds FROM live_room WHERE id=?",ops).get("free_seconds"),60);
        run(()->live.control(ops,null,true,"test",map("action","start")));
        run(()->live.control(ops,null,true,"test",map("action","settings","free_enabled",true,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true)));
        long saved=room;room=ops;
        try {
            long gift=id(run(()->live.saveProduct(null,map("kind","gift","name","运营检查礼物","name_en","Operations gift","price","1.00","priority",6,"enabled",true),"test")).get("id"));
            // Fixed appraisal rooms retain their category even if an administrator offers to clear the queue.
            long queued=id(apply(otherToken,"paid",tier,"19.90").get("id"));pay(queued,otherToken);eq(entry(queued).get("status"),"waiting");
            long unpaid=id(apply(buyerToken,"gift",gift,"1.00").get("id"));eq(entry(unpaid).get("status"),"pending_payment");
            denied(()->run(()->live.control(room,null,true,"test",map("action","switch"))));
            denied(()->run(()->live.control(room,null,true,"test",map("action","switch","clearQueue",true))));
            eq(db.one("SELECT mode FROM live_room WHERE id=?",room).get("mode"),"appraisal");eq(entry(queued).get("status"),"waiting");
            run(()->live.control(room,null,true,"test",map("action","clear_queue")));
            eq(entry(queued).get("status"),"refunded");
            pay(unpaid,buyerToken);eq(entry(unpaid).get("status"),"completed");
            denied(()->run(()->live.control(room,null,true,"test",map("action","switch","mode","shop"))));
            // The invited user sees when the invitation lapses; clearing the queue cancels it and frees the stage.
            long invited=id(apply(otherToken,"paid",tier,"19.90").get("id"));pay(invited,otherToken);action(invited,"invite");
            Map<String,Object> current=(Map<String,Object>)live.view(room,otherToken,false).get("currentEntry");
            long expires=Long.parseLong(current.get("invite_expires_ms").toString());require(expires>db.now()&&expires<=db.now()+30000,"邀请截止时间无效");
            long waiting=id(apply(buyerToken,"free",null,null).get("id"));
            run(()->live.control(room,null,true,"test",map("action","clear_queue")));
            eq(entry(invited).get("status"),"refunded");eq(entry(waiting).get("status"),"cancelled");eq(db.one("SELECT active_entry_id FROM live_room WHERE id=?",room).get("active_entry_id"),null);
            eq(db.count("SELECT COUNT(*) FROM live_refund WHERE entry_id=? AND reason='主播清空排队，未接通的申请已取消'",invited),1L);
            run(()->live.control(room,null,true,"test",map("action","end")));
        } finally {room=saved;}
    }
    void edgeCases() {
        run(()->{live.saveSettings(map("free_enabled",true,"paid_enabled",false,"gifts_enabled",true,"cohost_enabled",true),"test");return null;});
        denied(()->apply(buyerToken,"paid",tier,"19.90"));
        run(()->{live.saveSettings(map("free_enabled",true,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true),"test");return null;});
        long eid=id(apply(buyerToken,"paid",tier,"19.90").get("id"));pay(eid,buyerToken);action(eid,"invite");
        db.update("UPDATE live_entry SET invited_at=DATE_SUB(NOW(),INTERVAL 31 SECOND) WHERE id=?",eid);
        denied(()->run(()->{live.connected(room,eid,buyerToken);return null;}));lifecycle.advance(room);eq(entry(eid).get("status"),"refunded");
        long blocked=id(apply(buyerToken,"paid",tier,"19.90").get("id"));pay(blocked,buyerToken);
        denied(()->run(()->live.control(room,null,true,"test",map("action","switch"))));
        run(()->{live.restrict(room,null,true,"test",map("userId",buyer,"cohost_banned",true,"reason","测试活动申请限制"));return null;});
        lifecycle.advance(room);eq(entry(blocked).get("status"),"refunded");
        run(()->{live.restrict(room,null,true,"test",map("userId",buyer,"reason","解除限制"));return null;});
        db.update("INSERT IGNORE INTO live_keyword(word) VALUES('test-filter-word')");
        denied(()->run(()->{live.chat(room,buyerToken,map("text","TEST-FILTER-WORD"));return null;}));
        run(()->{live.chat(room,buyerToken,map("text","普通测试留言"));return null;});
        denied(()->run(()->{live.chat(room,buyerToken,map("text","快速重复"));return null;}));
    }
    void mediaPermissions()throws Exception {
        LiveMedia rtc=new LiveMedia();rtc.config=media;rtc.live=live;rtc.db=db;rtc.app=app;rtc.calls=live.calls;
        Map<String,Object> viewer=run(()->rtc.credentials(room,null));eq(viewer.get("role"),"audience");checkMedia(viewer,42);
        Map<String,Object> hostCred=run(()->rtc.credentials(room,hostToken));eq(hostCred.get("role"),"anchor");checkMedia(hostCred,63);
        long e=id(apply(buyerToken,"paid",tier,"19.90").get("id"));pay(e,buyerToken);
        eq(run(()->rtc.credentials(room,buyerToken)).get("role"),"audience");action(e,"invite");
        Map<String,Object> guest=run(()->rtc.credentials(room,buyerToken));eq(guest.get("userId"),"guest_"+e);eq(guest.get("expiresIn"),30);checkMedia(guest,63);
        action(e,"hangup");eq(run(()->rtc.credentials(room,buyerToken)).get("role"),"audience");
        eq(db.count("SELECT COUNT(*) FROM live_media_revoke WHERE room_id=? AND rtc_user_id=?",room,"guest_"+e),1L);
    }
    void checkMedia(Map<String,Object> c,int privileges)throws Exception {
        String key=c.get("privateMapKey").toString().replace('*','+').replace('-','/').replace('_','=');
        java.util.zip.InflaterInputStream in=new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(key)));
        byte[] raw=in.readAllBytes();in.close();Map<String,Object> sig=JSON.parseObject(new String(raw,java.nio.charset.StandardCharsets.UTF_8));
        eq(sig.get("TLS.identifier"),c.get("userId"));eq(sig.get("TLS.expire"),c.get("expiresIn"));
        java.nio.ByteBuffer buf=java.nio.ByteBuffer.wrap(Base64.getDecoder().decode(sig.get("TLS.userbuf").toString()));buf.get();int n=Short.toUnsignedInt(buf.getShort());buf.position(3+n);
        eq(Integer.toUnsignedLong(buf.getInt()),media.appId);eq(Integer.toUnsignedLong(buf.getInt()),room);buf.getInt();eq(buf.getInt(),privileges);
    }
    void remoteRefund(String channel) {
        // Synthetic confirmed payment: exercise durable refund retries without any provider network calls.
        long e=id(apply(buyerToken,"paid",tier,"19.90").get("id")),oid=id(entry(e).get("order_id"));String no="TEST"+UUID.randomUUID().toString().replace("-","");
        db.update("UPDATE auc_order SET status='pending_shipment',paid_at=NOW(),version=version+1 WHERE order_id=?",oid);
        db.update("INSERT INTO auc_payment(payment_no,order_id,user_id,channel,amount,status,paid_at) VALUES(?,?,?,?,19.90,'success',NOW())",no,oid,buyer,channel);
        if("shouqianba".equals(channel))db.update("INSERT INTO auc_sqb_payment(payment_no,order_id,order_no,user_id,merchant_id,environment,expected_terminal_sn,amount,status,provider_trade_no,payable_until) VALUES(?,?,?,?,?,'live','test-terminal',19.90,'completed',?,NOW())",no,oid,"TEST"+oid,buyer,PlatformShop.merchantId(mapper),"test-provider-"+oid);
        lifecycle.advance(room);eq(entry(e).get("status"),"waiting");
        db.update("UPDATE live_entry SET refund_due=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE id=?",e);lifecycle.advance(room);eq(entry(e).get("status"),"refunding");
        final int[] calls={0};
        lifecycle.sqb=new ShouqianbaGateway(){@Override public boolean refundFull(String payment,String terminal,String provider,BigDecimal amount,String request){eq(payment,no);eq(amount,"19.90");eq(request,"LR"+e);calls[0]++;if(calls[0]==1)throw new IllegalStateException("Simulated timeout");return calls[0]>=3;}};
        lifecycle.paypal=new PayPalPaymentService(){@Override public Map<String,Object> refund(String payment,String reason,String operator){eq(payment,no);calls[0]++;if(calls[0]==1)throw new IllegalStateException("Simulated timeout");return map("status",calls[0]>=3?"refunded":"refund_pending");}};
        for(int attempt=1;attempt<=3;attempt++){db.update("UPDATE live_refund SET next_attempt=NULL,lease_until=NULL WHERE entry_id=?",e);lifecycle.refunds();eq(entry(e).get("status"),attempt==3?"refunded":"refunding");}
        lifecycle.refunds();eq(calls[0],3);eq(db.one("SELECT status FROM auc_payment WHERE payment_no=?",no).get("status"),"refunded");
        eq(db.one("SELECT status FROM auc_order WHERE order_id=?",oid).get("status"),"refunded");eq(db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid),0L);
    }
    long lot() {
        String terms=JSON.toJSONString(map("returnPolicy","seven_days","shippingPolicy","free","fee","0","remoteProvinces",Collections.emptyList()));
        long gid=db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status,trade_terms) VALUES(?,'验收拍品','/profile/test.jpg',100,1,'auction','on_sale','approved',?)",PlatformShop.merchantId(mapper),terms);
        String rules=JSON.toJSONString(map("base","start_price","baseAmount","100","ratio","10","depositAmount","10","refundAt","offset","paymentHours",48,"penaltyPercent","100","goodsTerms",TradeTerms.read(terms)));
        long aid=db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,rule_snapshot) VALUES(?,100,100,10,10,NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),?)",gid,rules);
        run(()->{auctions.attach(room,map("auctionId",aid,"depositAmount","10","bidIncrement","10"),"test");return null;});return aid;
    }
    void auctionAction(long aid,String action){run(()->{auctions.control(room,aid,null,true,"test",map("action",action,"seconds",120));return null;});}
    Map<String,Object> depositOrder(long aid,String token){Map<String,Object> q=app.participation(token,aid,null);return run(()->app.payDeposit(token,aid,map("accepted",true,"addressId",q.get("addressId"),"freightAmount",q.get("freightAmount"))));}
    void reserve(long aid,String token){long oid=id(depositOrder(aid,token).get("orderId"));run(()->app.createPayment(token,oid,map("channel","balance")));deposits.tick();}
    /** Checkout deposits: nothing opens before verified payment, and every way out returns the money by the original route. */
    long ordinaryLot(String refundAt,String penalty,String terms){
        long gid=db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status,trade_terms) VALUES(?,'普通拍品','/profile/test.jpg',100,1,'auction','on_sale','approved',?)",PlatformShop.merchantId(mapper),terms);
        String rules=JSON.toJSONString(map("base","start_price","baseAmount","100","ratio","10","depositAmount","10","refundAt",refundAt,"paymentHours",48,"penaltyPercent",penalty,"goodsTerms",TradeTerms.read(terms)));
        return db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status,rule_snapshot) VALUES(?,100,100,10,10,DATE_SUB(NOW(),INTERVAL 1 MINUTE),DATE_ADD(NOW(),INTERVAL 1 DAY),'running',?)",gid,rules);
    }
    void finish(long aid){db.update("UPDATE auc_auction SET end_time=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE auction_id=?",aid);run(()->{settlement.settleAuction(aid);return null;});}
    static final String PLAIN_TERMS="{\"returnPolicy\":\"seven_days\",\"shippingPolicy\":\"free\",\"fee\":\"0\",\"remoteProvinces\":[]}";
    void ordinaryDeposits()throws Exception {
        String order="SELECT status FROM auc_order WHERE order_id=?",row="SELECT * FROM live_deposit_order WHERE order_id=?",balance="SELECT balance,frozen_balance FROM auc_user WHERE user_id=?";
        // An ordinary auction with confirmed rules collects by checkout: no wallet freeze, and bidding waits for payment.
        long aid=ordinaryLot("offset","100",PLAIN_TERMS);Map<String,Object> start=db.one(balance,buyer);
        long oid=id(depositOrder(aid,buyerToken).get("orderId"));eq(id(depositOrder(aid,buyerToken).get("orderId")),oid);eq(mapper.selectDeposit(aid,buyer),null);denied(()->run(()->app.bid(buyerToken,aid,map("amount","110"))));
        reserve(aid,buyerToken);Map<String,Object> held=mapper.selectDeposit(aid,buyer);eq(held.get("status"),"frozen");long buyerOrder=DepositSettlement.paidOrder(held.get("acceptedRules"));eq(db.one(balance,buyer).get("frozen_balance"),start.get("frozen_balance"));
        run(()->app.bid(buyerToken,aid,map("amount","110")));reserve(aid,otherToken);long otherOrder=DepositSettlement.paidOrder(mapper.selectDeposit(aid,other).get("acceptedRules"));run(()->app.bid(otherToken,aid,map("amount","120")));
        finish(aid);eq(db.one(row,buyerOrder).get("status"),"refund_pending");deposits.tick();deposits.tick();eq(db.one(row,buyerOrder).get("status"),"refunded");eq(db.one(order,buyerOrder).get("status"),"refunded");eq(db.one(balance,buyer).get("balance"),start.get("balance"));
        Map<String,Object> won=db.one("SELECT * FROM auc_order WHERE auction_id=?",aid);eq(won.get("pay_amount"),"110.00");run(()->app.createPayment(otherToken,id(won.get("order_id")),map("channel","balance")));
        eq(mapper.selectDeposit(aid,other).get("status"),"applied");eq(db.one(row,otherOrder).get("status"),"applied");eq(db.one(order,otherOrder).get("status"),"completed");eq(db.one("SELECT status FROM auc_order_settlement WHERE order_id=?",otherOrder).get("status"),"cancelled");
        // An auction with no confirmed rules keeps the frozen balance its buyers agreed to.
        long legacy=ordinaryLot("offset","100",PLAIN_TERMS);db.update("UPDATE auc_auction SET rule_snapshot=NULL WHERE auction_id=?",legacy);Map<String,Object> beforeLegacy=db.one(balance,buyer);
        eq(run(()->app.payDeposit(buyerToken,legacy,map())).get("orderId"),null);eq(mapper.selectDeposit(legacy,buyer).get("status"),"frozen");eq(new java.math.BigDecimal(db.one(balance,buyer).get("frozen_balance").toString()).subtract(new java.math.BigDecimal(beforeLegacy.get("frozen_balance").toString())).compareTo(java.math.BigDecimal.TEN),0);
        run(()->{DepositSettlement.cancelAuction(mapper,legacy);return null;});eq(db.one(balance,buyer).get("frozen_balance"),beforeLegacy.get("frozen_balance"));
        // A partial forfeiture cannot use a full-refund channel: the deposit closes and finance is told exactly what to return.
        long partial=ordinaryLot("received","50",PLAIN_TERMS);reserve(partial,buyerToken);long partialOrder=DepositSettlement.paidOrder(mapper.selectDeposit(partial,buyer).get("acceptedRules"));run(()->app.bid(buyerToken,partial,map("amount","110")));finish(partial);
        long partialSale=id(db.one("SELECT order_id FROM auc_order WHERE auction_id=?",partial).get("order_id"));run(()->{app.cancelOrder(buyerToken,partialSale);return null;});eq(mapper.selectDeposit(partial,buyer).get("status"),"review");
        run(()->{DepositSettlement.resolve(mapper,mapper.selectDeposit(partial,buyer),"forfeit_deposit","核验逾期未付","test");return null;});eq(mapper.selectDeposit(partial,buyer).get("status"),"deducted");eq(db.one(row,partialOrder).get("status"),"forfeited");
        if(!String.valueOf(db.one(row,partialOrder).get("last_error")).contains("其余5.00元需财务原路退回"))throw new AssertionError("partial forfeiture not flagged: "+db.one(row,partialOrder));
        // A review that clears the buyer refunds the whole deposit by the original route.
        long cleared=ordinaryLot("received","50",PLAIN_TERMS);reserve(cleared,buyerToken);long clearedOrder=DepositSettlement.paidOrder(mapper.selectDeposit(cleared,buyer).get("acceptedRules"));run(()->app.bid(buyerToken,cleared,map("amount","110")));finish(cleared);
        long clearedSale=id(db.one("SELECT order_id FROM auc_order WHERE auction_id=?",cleared).get("order_id"));run(()->{app.cancelOrder(buyerToken,clearedSale);return null;});
        run(()->{DepositSettlement.resolve(mapper,mapper.selectDeposit(cleared,buyer),"refund_deposit","核验后不予扣罚","test");return null;});deposits.tick();deposits.tick();eq(db.one(row,clearedOrder).get("status"),"refunded");
    }
    void overseasFreight()throws Exception {
        String config="UPDATE auc_app_config SET config_value=? WHERE config_key='delivery.overseas_freight'";
        eq(db.count("SELECT COUNT(*) FROM auc_app_config WHERE config_key='delivery.overseas_freight'"),1L);
        // Saving: the city is required abroad, the province and district are not, and "China" means a domestic address.
        denied(()->run(()->app.saveAddress(otherToken,null,map("receiverName","T","receiverPhone","+14155550132","country","美国","city","","detail","1 Main St"))));
        denied(()->run(()->app.saveAddress(otherToken,null,map("receiverName","T","receiverPhone","+14155550132","country","中国","city","Seattle","detail","1 Main St"))));
        Map<String,Object> saved=run(()->app.saveAddress(otherToken,null,map("receiverName","T","receiverPhone","+14155550132","country","美国","province","WA","city","Seattle","detail","1 Main St","postalCode","98101","isDefault",true)));
        long addressId=id(db.one("SELECT address_id FROM auc_address WHERE user_id=? AND country='美国' ORDER BY address_id DESC LIMIT 1",other).get("address_id"));
        // A client that sends no country, like the mini program, keeps the address abroad.
        run(()->app.saveAddress(otherToken,addressId,map("receiverName","T","receiverPhone","+14155550132","province","WA","city","Tacoma","district","","detail","2 Main St","isDefault",true)));eq(db.one("SELECT country FROM auc_address WHERE address_id=?",addressId).get("country"),"美国");
        // Closed by default: the address saves but cannot join an auction.
        db.update(config,"{\"enabled\":false,\"fee\":\"0.00\"}");long aid=ordinaryLot("offset","100",PLAIN_TERMS);denied(()->app.participation(otherToken,aid,null));
        // Open: the single fee replaces free shipping abroad; domestic quotes do not change.
        db.update(config,"{\"enabled\":true,\"fee\":\"300.00\"}");eq(new java.math.BigDecimal(app.participation(otherToken,aid,null).get("freightAmount").toString()).compareTo(new java.math.BigDecimal("300")),0);
        eq(new java.math.BigDecimal(app.participation(buyerToken,aid,null).get("freightAmount").toString()).signum(),0);
        // The buyer pays the fee they agreed to, even if the operator changes it before the sale closes.
        reserve(aid,otherToken);db.update(config,"{\"enabled\":true,\"fee\":\"999.00\"}");run(()->app.bid(otherToken,aid,map("amount","110")));finish(aid);
        Map<String,Object> won=db.one("SELECT * FROM auc_order WHERE auction_id=?",aid);eq(won.get("freight_amount"),"300.00");eq(won.get("pay_amount"),"400.00");if(!String.valueOf(won.get("address_snapshot")).contains("美国"))throw new AssertionError("country missing from the order");
        // One parcel per order, however many pieces it holds.
        java.lang.reflect.Method apply=AuctionAppService.class.getDeclaredMethod("applyItemFreight",List.class,Map.class);apply.setAccessible(true);
        Map<String,Object> first=map("goodsId",1L,"quantity",3),second=map("goodsId",2L,"quantity",1);apply.invoke(app,Arrays.asList(first,second),map("country","美国","overseasFreight","300.00"));
        eq(new java.math.BigDecimal(first.get("itemFreight").toString()).compareTo(new java.math.BigDecimal("300")),0);eq(new java.math.BigDecimal(second.get("itemFreight").toString()).signum(),0);
        // Bad settings never save, and an unstamped foreign address cannot be charged nothing by accident.
        denied(()->OverseasFreight.configuration("{\"enabled\":true,\"fee\":\"-1\"}"));denied(()->OverseasFreight.configuration("{\"fee\":\"10\"}"));denied(()->OverseasFreight.charged(map("country","美国")));
        db.update(config,"{\"enabled\":false,\"fee\":\"0.00\"}");db.update("DELETE FROM auc_address WHERE address_id=?",addressId);
    }
    void deposits()throws Exception {
        room=id(run(()->live.saveRoom(null,map("title","保证金验收","title_en","Deposit acceptance","host_user_id",host,"mode","auction"),"test")).get("id"));run(()->live.control(room,null,true,"test",map("action","start")));
        String order="SELECT status FROM auc_order WHERE order_id=?",row="SELECT * FROM live_deposit_order WHERE order_id=?",balance="SELECT balance FROM auc_user WHERE user_id=?";
        // A deposit above the starting price could not be fully applied, and channels refund in full only.
        denied(()->run(()->{long gid=db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status,trade_terms) VALUES(?,'高保证金','/profile/test.jpg',100,1,'auction','on_sale','approved','{}')",PlatformShop.merchantId(mapper));long big=db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,rule_snapshot) VALUES(?,100,100,10,10,NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),?)",gid,JSON.toJSONString(map("depositAmount","10")));auctions.attach(room,map("auctionId",big,"depositAmount","100.01","bidIncrement","10"),"test");return null;}));
        // Unpaid: the order is reused, no deposit exists and bidding stays closed.
        long aid=lot();Object before=db.one(balance,buyer).get("balance");
        long oid=id(depositOrder(aid,buyerToken).get("orderId"));eq(id(depositOrder(aid,buyerToken).get("orderId")),oid);eq(db.count("SELECT COUNT(*) FROM auc_order WHERE order_type='live_deposit' AND user_id=? AND order_id=?",buyer,oid),1L);
        eq(mapper.selectDeposit(aid,buyer),null);auctionAction(aid,"start");denied(()->run(()->app.bid(buyerToken,aid,map("amount","110"))));
        Map<?,?> viewed=(Map<?,?>)((Map<?,?>)live.view(room,buyerToken,false).get("auction")).get("bidding");eq(((Map<?,?>)viewed.get("depositPayment")).get("orderId"),oid);eq(((Map<?,?>)viewed.get("depositPayment")).get("state"),"unpaid");eq(viewed.get("depositPaid"),false);
        // An abandoned order closes and a new attempt starts cleanly.
        run(()->{app.cancelOrder(buyerToken,oid);return null;});deposits.tick();eq(db.one(row,oid).get("status"),"closed");
        // Paid: bidding opens with no wallet freeze, and the deposit records its own order.
        reserve(aid,buyerToken);Map<String,Object> held=mapper.selectDeposit(aid,buyer);eq(held.get("status"),"frozen");long buyerOrder=DepositSettlement.paidOrder(held.get("acceptedRules"));
        eq(db.one(row,buyerOrder).get("status"),"held");eq(db.one(row,buyerOrder).get("channel"),"balance");run(()->app.bid(buyerToken,aid,map("amount","110")));
        // Winner keeps the deposit as payment: its order closes and earns nothing, so the seller is credited only once.
        reserve(aid,otherToken);long otherOrder=DepositSettlement.paidOrder(mapper.selectDeposit(aid,other).get("acceptedRules"));run(()->app.bid(otherToken,aid,map("amount","120")));
        auctionAction(aid,"hammer");run(()->{settlement.settleAuction(aid);return null;});
        eq(db.one(row,buyerOrder).get("status"),"refund_pending");eq(mapper.selectDeposit(aid,buyer).get("status"),"released");deposits.tick();deposits.tick();
        eq(db.one(row,buyerOrder).get("status"),"refunded");eq(db.one(order,buyerOrder).get("status"),"refunded");eq(db.one(balance,buyer).get("balance"),before);
        eq(db.count("SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_no=?","LIVE_DEPOSIT_REFUND_"+buyerOrder),1L);eq(db.one("SELECT status FROM auc_order_settlement WHERE order_id=?",buyerOrder).get("status"),"cancelled");
        Map<String,Object> won=db.one("SELECT * FROM auc_order WHERE auction_id=?",aid);eq(won.get("pay_amount"),"110.00");run(()->app.createPayment(otherToken,id(won.get("order_id")),map("channel","balance")));
        eq(mapper.selectDeposit(aid,other).get("status"),"applied");eq(db.one(row,otherOrder).get("status"),"applied");eq(db.one(order,otherOrder).get("status"),"completed");eq(db.one("SELECT status FROM auc_order_settlement WHERE order_id=?",otherOrder).get("status"),"cancelled");
        // Payment confirmed after the lot closed goes straight back, and never creates a deposit.
        long late=lot();long lateOrder=id(depositOrder(late,buyerToken).get("orderId"));auctionAction(late,"fail");run(()->app.createPayment(buyerToken,lateOrder,map("channel","balance")));deposits.tick();
        eq(db.one(row,lateOrder).get("status"),"refunded");eq(mapper.selectDeposit(late,buyer),null);eq(db.one(balance,buyer).get("balance"),before);
        // A second paid order for the same buyer and lot is returned rather than stacked.
        long twice=lot();long second=syntheticDeposit(twice,buyer,"balance","10.00");db.update("INSERT INTO auc_deposit(auction_id,user_id,amount,status) VALUES(?,?,10,'frozen')",twice,buyer);deposits.tick();eq(db.one(row,second).get("status"),"refunded");
        // A payment that does not match the amount owed stops for a person.
        long mismatch=lot();long wrong=syntheticDeposit(mismatch,buyer,"balance","9.99");deposits.tick();eq(db.one(row,wrong).get("status"),"review");eq(mapper.selectDeposit(mismatch,buyer),null);
        // Winner defaults: the deposit is forfeited with no wallet movement and the order closes without revenue.
        long defaulted=lot();reserve(defaulted,buyerToken);long defaultOrder=DepositSettlement.paidOrder(mapper.selectDeposit(defaulted,buyer).get("acceptedRules"));Object paidBalance=db.one(balance,buyer).get("balance");
        auctionAction(defaulted,"start");run(()->app.bid(buyerToken,defaulted,map("amount","110")));auctionAction(defaulted,"hammer");run(()->{settlement.settleAuction(defaulted);return null;});
        long saleOrder=id(db.one("SELECT order_id FROM auc_order WHERE auction_id=?",defaulted).get("order_id"));run(()->{app.cancelOrder(buyerToken,saleOrder);return null;});
        eq(mapper.selectDeposit(defaulted,buyer).get("status"),"deducted");eq(db.one(row,defaultOrder).get("status"),"forfeited");eq(db.one(order,defaultOrder).get("status"),"completed");eq(db.one(balance,buyer).get("balance"),paidBalance);
        deposits.tick();eq(db.one(row,defaultOrder).get("status"),"forfeited");
        run(()->{relist.relist(saleOrder);return null;});
        // Channel refunds retry with one request number until the provider confirms, and the money is never returned twice.
        for(String channel:new String[]{"shouqianba","paypal"}) {
            long lot=lot();long paid=syntheticDeposit(lot,other,channel,"10.00");deposits.tick();eq(db.one(row,paid).get("status"),"held");
            Object otherBalance=db.one(balance,other).get("balance");String no=db.one(row,paid).get("payment_no").toString();final int[] calls={0};
            deposits.sqb=new ShouqianbaGateway(){@Override public boolean refundFull(String payment,String terminal,String provider,BigDecimal amount,String request){eq(payment,no);eq(amount,"10.00");eq(request,"LD"+paid);calls[0]++;if(calls[0]==1)throw new IllegalStateException("Simulated timeout");return calls[0]>=3;}};
            deposits.paypal=new PayPalPaymentService(){@Override public Map<String,Object> refund(String payment,String reason,String operator){eq(payment,no);eq(operator,LiveDeposits.REFUND_OPERATOR);calls[0]++;if(calls[0]==1)throw new IllegalStateException("Simulated timeout");return map("status",calls[0]>=3?"refunded":"refund_pending");}};
            auctionAction(lot,"fail");eq(db.one(row,paid).get("status"),"refund_pending");eq(deposits.ownsRefund(no),true);
            for(int attempt=1;attempt<=3;attempt++){db.update("UPDATE live_deposit_order SET next_attempt=NULL,lease_until=NULL WHERE order_id=?",paid);deposits.tick();eq(db.one(row,paid).get("status"),attempt==3?"refunded":"refund_pending");}
            deposits.tick();eq(calls[0],3);eq(db.one("SELECT status FROM auc_payment WHERE payment_no=?",no).get("status"),"refunded");eq(db.one(order,paid).get("status"),"refunded");eq(db.one(balance,other).get("balance"),otherBalance);
            if("shouqianba".equals(channel))eq(db.one("SELECT status FROM auc_sqb_payment WHERE payment_no=?",no).get("status"),"refunded");
        }
        LiveRecords records=new LiveRecords();records.db=db;records.live=live;Map<String,String> filter=new HashMap<>();filter.put("status","forfeited");filter.put("orderId",String.valueOf(defaultOrder));
        eq(LiveRecordsChecks.rows(records.admin("deposits",filter)).get(0).get("order_id"),defaultOrder);
        eq(db.count("SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_type='deposit_freeze' AND related_id IN (?,?,?)",aid,late,defaulted),0L);
    }
    /** Confirmed provider payment without any network call. */
    long syntheticDeposit(long aid,long uid,String channel,String paidAmount) {
        String token=uid==buyer?buyerToken:otherToken;long oid=id(depositOrder(aid,token).get("orderId"));String no="TEST"+UUID.randomUUID().toString().replace("-","");
        db.update("UPDATE auc_order SET status='pending_shipment',paid_at=NOW(),version=version+1 WHERE order_id=?",oid);
        db.update("INSERT INTO auc_payment(payment_no,order_id,user_id,channel,amount,status,paid_at) VALUES(?,?,?,?,?,'success',NOW())",no,oid,uid,channel,paidAmount);
        if("shouqianba".equals(channel))db.update("INSERT INTO auc_sqb_payment(payment_no,order_id,order_no,user_id,merchant_id,environment,expected_terminal_sn,amount,status,provider_trade_no,payable_until) VALUES(?,?,?,?,?,'live','test-terminal',?,'completed',?,NOW())",no,oid,"TEST"+oid,uid,PlatformShop.merchantId(mapper),paidAmount,"test-provider-"+oid);
        return oid;
    }
    void auctions()throws Exception {
        room=id(run(()->live.saveRoom(null,map("title","竞拍验收","title_en","Auction acceptance","host_user_id",host,"mode","auction"),"test")).get("id"));run(()->live.control(room,null,true,"test",map("action","start")));
        long aid=lot();denied(()->run(()->app.payDeposit(buyerToken,aid,map("accepted",true))));
        for(long uid:new long[]{buyer,other})run(()->{live.verify(uid,map("status","approved","reference","local-test"),"test");return null;});
        db.update("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,province,city,district,detail,is_default) VALUES(?,'测试','13800000000','北京市','北京市','朝阳区','本地测试，不发货',1)",buyer);
        // The second bidder is an overseas buyer: a +country-code delivery number must not block the deposit.
        denied(()->run(()->app.saveAddress(otherToken,null,map("receiverName","海外测试","receiverPhone","+0123","province","北京市","city","北京市","district","朝阳区","detail","本地测试，不发货"))));
        run(()->app.saveAddress(otherToken,null,map("receiverName","海外测试","receiverPhone","+1 415-555-0132","province","北京市","city","北京市","district","朝阳区","detail","本地测试，不发货","isDefault",true)));
        eq(db.one("SELECT receiver_phone FROM auc_address WHERE user_id=? AND is_default=1",other).get("receiver_phone"),"+14155550132");
        reserve(aid,buyerToken);reserve(aid,otherToken);auctionAction(aid,"start");db.update("UPDATE auc_auction SET end_time=DATE_ADD(NOW(),INTERVAL 5 SECOND) WHERE auction_id=?",aid);
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);List<Future<Boolean>> attempts=new ArrayList<>();
        for(String token:new String[]{buyerToken,otherToken})attempts.add(pool.submit(()->{start.await();try{run(()->app.bid(token,aid,map("amount","110"),"127.0.0.1"));return true;}catch(com.ruoyi.common.exception.ServiceException rejected){return false;}}));
        start.countDown();int wins=0;for(Future<Boolean> f:attempts)if(f.get())wins++;pool.shutdown();eq(wins,1);eq(db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=?",aid),1L);
        long winner=id(db.one("SELECT winner_user_id FROM auc_auction WHERE auction_id=?",aid).get("winner_user_id"));String winnerToken=winner==buyer?buyerToken:otherToken;
        eq(((Map<?,?>)live.view(room,buyerToken,false).get("auction")).get("paymentHours"),48);
        // Two-character nicknames show only their first character in public bid lists.
        String name=db.one("SELECT nickname FROM auc_user WHERE user_id=?",winner).get("nickname").toString();
        db.update("UPDATE auc_user SET nickname='张三' WHERE user_id=?",winner);eq(mapper.selectAuctionBids(aid).get(0).get("title"),"张**");
        db.update("UPDATE auc_user SET nickname=? WHERE user_id=?",name,winner);
        long seconds=db.count("SELECT TIMESTAMPDIFF(SECOND,NOW(),end_time) FROM auc_auction WHERE auction_id=?",aid);require(seconds>=8&&seconds<=10,"最后10秒延时未生效");
        auctionAction(aid,"pause");
        Object paused=((Map<?,?>)live.view(room,buyerToken,false).get("auction")).get("pausedSeconds");require(Integer.parseInt(paused.toString())>0,"暂停必须返回冻结的剩余秒数");
        db.update("UPDATE auc_auction SET end_time=DATE_SUB(NOW(),INTERVAL 1 MINUTE) WHERE auction_id=?",aid);
        eq(((Map<?,?>)live.view(room,buyerToken,false).get("auction")).get("pausedSeconds"),paused);
        denied(()->run(()->app.bid(winner==buyer?otherToken:buyerToken,aid,map("amount","120"))));auctionAction(aid,"resume");auctionAction(aid,"hammer");
        String roomVersion="SELECT r.version FROM live_room r JOIN live_lot l ON l.room_id=r.id WHERE l.auction_id=?";long beforeSettle=db.count(roomVersion,aid);
        run(()->{settlement.settleAuction(aid);return null;});require(db.count(roomVersion,aid)>beforeSettle,"自动结算后必须更新直播间版本以立即推送");
        Map<String,Object> o=db.one("SELECT * FROM auc_order WHERE auction_id=?",aid);eq(o.get("pay_amount"),"100.00");eq(db.count("SELECT TIMESTAMPDIFF(HOUR,created_at,payment_deadline) FROM auc_order WHERE order_id=?",o.get("order_id")),48L);
        run(()->app.createPayment(winnerToken,id(o.get("order_id")),map("channel","balance")));eq(mapper.selectDeposit(aid,winner).get("status"),"applied");
        long failed=lot();reserve(failed,buyerToken);auctionAction(failed,"start");run(()->app.bid(buyerToken,failed,map("amount","110")));auctionAction(failed,"hammer");run(()->{settlement.settleAuction(failed);return null;});
        long oid=id(db.one("SELECT order_id FROM auc_order WHERE auction_id=?",failed).get("order_id"));run(()->{app.cancelOrder(buyerToken,oid);return null;});eq(mapper.selectDeposit(failed,buyer).get("status"),"deducted");
        eq(db.one("SELECT forfeited_amount FROM auc_deposit WHERE auction_id=? AND user_id=?",failed,buyer).get("forfeited_amount"),"10.00");
        db.update("INSERT INTO live_lot_detail(auction_id,planned_at,title_en,description_en,duration_seconds) VALUES(?,NOW(),'Relist title','Relist details',90)",failed);
        run(()->{relist.relist(oid);return null;});run(()->{relist.relist(oid);return null;});eq(db.count("SELECT COUNT(*) FROM live_relist WHERE order_id=?",oid),1L);
        Map<String,Object> copied=db.one("SELECT d.* FROM live_lot_detail d JOIN live_relist r ON r.new_auction_id=d.auction_id WHERE r.order_id=?",oid);
        eq(copied.get("title_en"),"Relist title");eq(copied.get("description_en"),"Relist details");eq(copied.get("duration_seconds"),90);require(copied.get("planned_at")==null,"重拍不能沿用过期预告时间");
        live.view(room,buyerToken,false);
        long expired=lot();reserve(expired,buyerToken);auctionAction(expired,"start");run(()->app.bid(buyerToken,expired,map("amount","110")));auctionAction(expired,"hammer");run(()->{settlement.settleAuction(expired);return null;});
        long expiredOrder=id(db.one("SELECT order_id FROM auc_order WHERE auction_id=?",expired).get("order_id"));db.update("UPDATE auc_order SET payment_deadline=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE order_id=?",expiredOrder);
        require(mapper.selectOrdersToAutoClose().stream().anyMatch(row->id(row.get("orderId"))==expiredOrder),"Expired fixture must be in the scheduler batch: "+expiredOrder);
        run(()->{settlement.advanceOrders();return null;});eq(db.one("SELECT status FROM auc_order WHERE order_id=?",expiredOrder).get("status"),"cancelled");eq(mapper.selectDeposit(expired,buyer).get("status"),"deducted");
        run(()->{relist.relist(expiredOrder);return null;});
        long unsold=lot();reserve(unsold,buyerToken);reserve(unsold,otherToken);auctionAction(unsold,"start");
        run(()->app.bid(buyerToken,unsold,map("amount","110")));auctionAction(unsold,"fail");
        eq(db.one("SELECT status FROM auc_auction WHERE auction_id=?",unsold).get("status"),"failed");
        eq(mapper.selectDeposit(unsold,buyer).get("status"),"released");eq(mapper.selectDeposit(unsold,other).get("status"),"released");
        eq(db.count("SELECT COUNT(*) FROM auc_order WHERE auction_id=?",unsold),0L);
        denied(()->run(()->app.bid(otherToken,unsold,map("amount","120"))));
        // The generic admin "start now" must not bypass the live room's countdown and push.
        long guarded=lot();AuctionAdminService admin=new AuctionAdminService();set(admin,"mapper",mapper);
        denied(()->admin.action("auctions",guarded,map("action","start"),"test"));eq(db.one("SELECT status FROM auc_auction WHERE auction_id=?",guarded).get("status"),"preview");
        long unstarted=lot();reserve(unstarted,buyerToken);reserve(unstarted,otherToken);
        run(()->live.control(room,null,true,"test",map("action","end")));
        eq(db.count("SELECT COUNT(*) FROM auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id WHERE l.room_id=? AND a.status='preview'",room),0L);
        eq(db.one("SELECT status FROM auc_auction WHERE auction_id=?",unstarted).get("status"),"failed");
        eq(mapper.selectDeposit(unstarted,buyer).get("status"),"released");eq(mapper.selectDeposit(unstarted,other).get("status"),"released");
        eq(db.count("SELECT COUNT(*) FROM live_deposit_order WHERE auction_id=? AND status='refund_pending'",unstarted),2L);deposits.tick();
        eq(db.count("SELECT COUNT(*) FROM live_deposit_order WHERE auction_id=? AND status='refunded'",unstarted),2L);
        eq(db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=? AND action='fail' AND subject_id=? AND detail LIKE '%session_ended%'",room,unstarted),1L);
        denied(()->reserve(unstarted,buyerToken));
    }
}
