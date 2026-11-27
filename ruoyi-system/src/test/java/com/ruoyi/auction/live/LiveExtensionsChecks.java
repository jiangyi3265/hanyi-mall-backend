package com.ruoyi.auction.live;

import java.util.*;
import java.util.concurrent.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Real SQL checks confined to the synthetic loopback database; no live payments or cloud calls. */
public class LiveExtensionsChecks {
    LiveFlowChecks f;LiveProxyBids proxy;LiveShowcase show;LiveCatalogue catalogue;String version;
    public static void main(String[]args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Only isolated local test DB");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveExtensionsChecks t=new LiveExtensionsChecks();t.setup(args[0]);t.proxies();t.concurrent();
        t.f.tx.execute(tx->{try{t.catalogue();return null;}finally{tx.setRollbackOnly();}});
        System.out.println("PASS: proxy maxima, equal-cap priority, manual response, cancellation, stale revision, KYC/bans/deposits, pause/hammer, concurrent atomic bids, private caps, catalogue pagination/search/visibility, owned subscriptions and idempotent inbox");
    }
    void setup(String url)throws Exception {
        f=new LiveFlowChecks();f.setup(url);LiveAgreements a=new LiveAgreements();a.db=f.db;
        for(String kind:new String[]{"auction","appraisal","privacy"}){long doc=id(a.draft(map("kind",kind,"title","本地扩展测试协议","title_en","Local extensions test terms","content","仅本地合成测试，不用于正式运营。","content_en","Synthetic local tests only."),"test").get("id"));f.run(()->{a.publish(doc,"test");return null;});}version=a.bundle().get("version").toString();
        proxy=new LiveProxyBids();proxy.db=f.db;proxy.orders=f.mapper;proxy.agreements=a;proxy.guard=new LiveAuctionGuard();proxy.guard.db=f.db;proxy.guard.enabled=true;set(f.app,"liveProxyBids",proxy);set(f.auctions,"liveProxyBids",proxy);
        show=new LiveShowcase();show.db=f.db;show.live=f.live;show.app=f.app;
        catalogue=new LiveCatalogue();catalogue.db=f.db;catalogue.live=f.live;catalogue.app=f.app;catalogue.auctions=f.auctions;catalogue.orders=f.mapper;
        f.room=id(f.run(()->f.live.saveRoom(null,map("title","代理出价验收","title_en","Proxy acceptance","mode","auction","host_user_id",f.host),"test")).get("id"));
        f.run(()->f.live.control(f.room,f.hostToken,false,"",map("action","start")));
        for(long uid:new long[]{f.buyer,f.other}){f.run(()->{f.live.verify(uid,map("status","approved","reference","local-test"),"test");return null;});f.db.update("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,province,city,district,detail,is_default) VALUES(?,'测试','13800000000','北京市','北京市','朝阳区','本地测试不发货',1)",uid);}
    }
    long lot(){f.run(()->{for(Map<String,Object>a:f.db.list("SELECT a.auction_id FROM auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id WHERE l.room_id=? AND a.status='running' AND a.end_time<=NOW()",f.room))f.settlement.settleAuction(id(a.get("auction_id")));return null;});long aid=f.lot();f.reserve(aid,f.buyerToken);f.reserve(aid,f.otherToken);f.auctionAction(aid,"start");return aid;}
    Map<String,Object> authorize(long aid,String token,String maximum,boolean active){Map<?,?>mine=(Map<?,?>)f.app.liveProxy(token,aid).get("instruction");return f.run(()->f.app.configureLiveProxy(token,aid,map("active",active,"maximum",maximum,"accepted",true,"termsVersion",version,"revision",mine==null?0:mine.get("revision")),"127.0.0.1"));}
    // Matching/priority checks advance only the synthetic job clock. Real timing has its own suite.
    void respondDue(long aid){f.db.update("UPDATE live_proxy_response SET due_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE auction_id=?",aid);f.run(()->{f.app.respondToLiveProxy(aid);return null;});}
    Map<String,Object> config(long aid,String token,String maximum,boolean active){Map<String,Object> result=authorize(aid,token,maximum,active);respondDue(aid);return result;}
    void price(long aid,String amount,long winner){Map<String,Object>a=f.db.one("SELECT current_price,winner_user_id FROM auc_auction WHERE auction_id=?",aid);eq(a.get("current_price"),amount);eq(a.get("winner_user_id"),winner);}
    void proxies() {
        long aid=lot();config(aid,f.buyerToken,"200",true);price(aid,"110.00",f.buyer);
        eq(f.app.liveProxy(f.otherToken,aid).get("instruction"),null);
        config(aid,f.buyerToken,"200",true);price(aid,"110.00",f.buyer);eq(f.db.count("SELECT priority_seq FROM live_proxy_bid WHERE auction_id=? AND user_id=?",aid,f.buyer),1);
        config(aid,f.otherToken,"180",true);price(aid,"190.00",f.buyer);
        config(aid,f.otherToken,"200",true);price(aid,"200.00",f.buyer);
        denied(()->config(aid,f.otherToken,"199",true));price(aid,"200.00",f.buyer);
        long count=f.db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=?",aid);
        denied(()->f.run(()->f.app.configureLiveProxy(f.buyerToken,aid,map("active",false,"revision",0),"")));
        eq(f.db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=?",aid),count);
        config(aid,f.buyerToken,"300",true);price(aid,"200.00",f.buyer);
        f.db.update("UPDATE auc_auction SET end_time=DATE_ADD(NOW(),INTERVAL 5 SECOND) WHERE auction_id=?",aid);
        Map<String,Object>r=f.run(()->f.app.bid(f.otherToken,aid,map("amount","210"),""));eq(r.get("status"),"leading");eq(r.get("currentPrice"),"210.00");price(aid,"210.00",f.other);respondDue(aid);price(aid,"220.00",f.buyer);
        require(f.db.count("SELECT TIMESTAMPDIFF(SECOND,NOW(),end_time) FROM auc_auction WHERE auction_id=?",aid)>=8,"Automatic response lost anti-sniping extension");
        config(aid,f.buyerToken,"300",false);f.run(()->f.app.bid(f.otherToken,aid,map("amount","230"),""));price(aid,"230.00",f.other);
        config(aid,f.buyerToken,"300",true);price(aid,"240.00",f.buyer);
        f.auctionAction(aid,"pause");denied(()->config(aid,f.otherToken,"400",true));denied(()->f.run(()->f.app.bid(f.otherToken,aid,map("amount","250"),"")));
        config(aid,f.buyerToken,"300",false);f.auctionAction(aid,"resume");config(aid,f.buyerToken,"300",true);
        f.db.update("UPDATE live_verification SET status='rejected' WHERE user_id=?",f.buyer);
        f.run(()->f.app.bid(f.otherToken,aid,map("amount","250"),""));respondDue(aid);price(aid,"250.00",f.other);denied(()->config(aid,f.buyerToken,"400",true));
        f.db.update("UPDATE live_verification SET status='approved' WHERE user_id=?",f.buyer);
        f.run(()->{f.live.restrict(f.room,null,true,"test",map("userId",f.buyer,"blocked",true,"reason","本地检查"));return null;});
        denied(()->config(aid,f.buyerToken,"400",true));config(aid,f.buyerToken,"300",false);
        f.run(()->{f.live.restrict(f.room,null,true,"test",map("userId",f.buyer,"reason","解除本地限制"));return null;});
        config(aid,f.buyerToken,"300",true);price(aid,"260.00",f.buyer);
        f.db.update("UPDATE auc_deposit SET status='released' WHERE auction_id=? AND user_id=?",aid,f.buyer);
        f.run(()->f.app.bid(f.otherToken,aid,map("amount","270"),""));respondDue(aid);price(aid,"270.00",f.other);
        f.db.update("UPDATE auc_deposit SET status='frozen' WHERE auction_id=? AND user_id=?",aid,f.buyer);
        f.auctionAction(aid,"hammer");denied(()->config(aid,f.buyerToken,"400",true));config(aid,f.buyerToken,"300",false);
        require(!com.alibaba.fastjson2.JSON.toJSONString(f.live.view(f.room,f.otherToken,false)).contains("maximum"),"Private cap in public room view");
        eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=? AND action IN ('set_proxy','stop_proxy') AND JSON_LENGTH(detail)>0",f.room),0);
        eq(f.db.count("SELECT COUNT(*) FROM live_proxy_authorization WHERE auction_id=?",aid),12);
        eq(f.db.one("SELECT maximum FROM live_proxy_authorization WHERE auction_id=? AND user_id=? ORDER BY revision LIMIT 1",aid,f.buyer).get("maximum"),"200.00");
        long tie=lot();config(tie,f.buyerToken,"200",true);config(tie,f.otherToken,"300",true);price(tie,"210.00",f.other);config(tie,f.buyerToken,"300",true);price(tie,"300.00",f.other);
        require(f.db.count("SELECT priority_seq FROM live_proxy_bid WHERE auction_id=? AND user_id=?",tie,f.buyer)>f.db.count("SELECT priority_seq FROM live_proxy_bid WHERE auction_id=? AND user_id=?",tie,f.other),"Changing cap kept old priority");f.auctionAction(tie,"hammer");
    }
    void concurrent()throws Exception {
        long aid=lot();ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch latch=new CountDownLatch(1);List<Future<?>> results=new ArrayList<>();
        for(String token:new String[]{f.buyerToken,f.otherToken})results.add(pool.submit(()->{try{latch.await();return authorize(aid,token,"200",true);}catch(InterruptedException e){throw new RuntimeException(e);}}));
        latch.countDown();try{for(Future<?>r:results)r.get(20,TimeUnit.SECONDS);}finally{pool.shutdownNow();}
        respondDue(aid);
        long winner=f.db.count("SELECT user_id FROM live_proxy_bid WHERE auction_id=? ORDER BY priority_seq LIMIT 1",aid);price(aid,"200.00",winner);
        eq(f.db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=? AND status='leading'",aid),1);eq(f.db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=? AND amount>200",aid),0);
        f.auctionAction(aid,"hammer");
        // Both orderings must converge: manual bid before proxy authorization, or after it.
        long mixed=lot();ExecutorService mixedPool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);
        try{
            Future<?> proxyRequest=mixedPool.submit(()->{try{start.await();return authorize(mixed,f.buyerToken,"200",true);}catch(InterruptedException e){throw new RuntimeException(e);}});
            Future<?> manualRequest=mixedPool.submit(()->{try{start.await();return f.run(()->f.app.bid(f.otherToken,mixed,map("amount","150"),""));}catch(InterruptedException e){throw new RuntimeException(e);}});
            start.countDown();proxyRequest.get(20,TimeUnit.SECONDS);manualRequest.get(20,TimeUnit.SECONDS);respondDue(mixed);
            price(mixed,"160.00",f.buyer);eq(f.db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=? AND status='leading'",mixed),1);
        }finally{mixedPool.shutdownNow();}f.auctionAction(mixed,"hammer");
    }
    void catalogue() {
        f.room=id(f.live.saveRoom(null,map("title","预展%测试","title_en","Preview%test","mode","auction","host_user_id",f.host),"test").get("id"));long rid=f.room;
        denied(()->show.lots(rid,null,1));denied(()->show.subscribe(rid,f.buyerToken,true));
        f.live.control(rid,f.hostToken,false,"",map("action","preview"));
        for(int i=0;i<23;i++)f.lot();eq(show.lots(rid,null,1).get("total"),23);eq(LiveCatalogueChecks.rows(show.lots(rid,null,2)).size(),3);
        long aid=id(LiveCatalogueChecks.rows(show.lots(rid,null,1)).get(0).get("auction_id"));f.db.update("UPDATE auc_goods g JOIN auc_auction a ON a.goods_id=g.goods_id SET g.storefront_hidden=1 WHERE a.auction_id=?",aid);eq(show.lots(rid,null,1).get("total"),22);
        eq(show.rooms(null,"all","预展%测试",false,1).get("total"),1);eq(show.rooms(null,"all","预展_测试",false,1).get("total"),0);denied(()->show.rooms(null,"all","",true,1));
        show.subscribe(rid,f.buyerToken,true);show.subscribe(rid,f.buyerToken,true);eq(show.rooms(f.buyerToken,"all","",true,1).get("total"),1);eq(show.rooms(f.otherToken,"all","",true,1).get("total"),0);
        catalogue.schedule(rid,f.hostToken,false,"",map("plannedAt",f.db.now()+120000));show.remind();show.remind();
        eq(f.db.count("SELECT COUNT(*) FROM live_session_notice WHERE room_id=? AND user_id=?",rid,f.buyer),2);
        eq(catalogue.notices(f.otherToken,1).get("total"),0);
        long notice=id(LiveCatalogueChecks.rows(catalogue.notices(f.buyerToken,1)).get(0).get("id"));catalogue.readSessionNotice(f.otherToken,notice);eq(catalogue.notices(f.buyerToken,1).get("unread"),2);catalogue.readSessionNotice(f.buyerToken,notice);eq(catalogue.notices(f.buyerToken,1).get("unread"),1);
        f.live.control(rid,f.hostToken,false,"",map("action","start"));eq(catalogue.notices(f.buyerToken,1).get("total"),3);
        show.subscribe(rid,f.buyerToken,false);LiveShowcase.notifyRoom(f.db,rid,"catalogue_changed","new");eq(catalogue.notices(f.buyerToken,1).get("total"),3);
        f.live.restrict(rid,null,true,"test",map("userId",f.other,"blocked",true,"reason","本地测试"));denied(()->show.lots(rid,f.otherToken,1));denied(()->show.subscribe(rid,f.otherToken,true));eq(show.rooms(f.otherToken,"all","预展%测试",false,1).get("total"),0);
        for(int i=0;i<22;i++)f.db.update("INSERT INTO live_session_notice(user_id,room_id,kind,event_key,title) VALUES(?,?,'catalogue_changed',?,'分页')",f.buyer,rid,"test"+i);
        eq(catalogue.notices(f.buyerToken,1).get("total"),25);eq(LiveCatalogueChecks.rows(catalogue.notices(f.buyerToken,2)).size(),5);
        denied(()->show.lots(rid,null,0));
    }
}
