package com.ruoyi.auction.live;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Durable delayed responses through the normal application service, on synthetic loopback data only. */
public final class LiveProxyDelayChecks {
    private LiveExtensionsChecks fixture;
    private LiveFlowChecks f;

    public static void main(String[] args) throws Exception {
        if(args.length!=1 || !args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))
            throw new IllegalArgumentException("Only isolated loopback:33628/hanyi_live_test is permitted");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveProxyDelayChecks test=new LiveProxyDelayChecks();
        test.fixture=new LiveExtensionsChecks();
        test.fixture.setup(args[0]);
        test.f=test.fixture.f;
        test.realDelayAndRestart();
        test.manualBidReschedules();
        test.cancelAndChange();
        test.concurrentWorkers();
        test.rollbackAndRetry();
        test.pauseResumeAndDeadline();
        test.ordinaryAuction();
        test.linkedStoreAuction();
        System.out.println("PASS: real ten-second delay from the latest accepted bid in native and linked auctions, durable restart recovery, cancellation and cap changes, two competing workers, atomic rollback/retry, pause/resume, hammer/failure/expiry and ordinary-auction isolation");
    }

    private void authorize(long auction, String token, String cap, boolean active) {
        fixture.authorize(auction, token, cap, active);
    }

    private long due(long auction) {
        return f.db.count("SELECT CAST(UNIX_TIMESTAMP(due_at)*1000 AS UNSIGNED) FROM live_proxy_response WHERE auction_id=?",auction);
    }

    private long bids(long auction) {
        return f.db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=?",auction);
    }

    private long pending(long auction) {
        return f.db.count("SELECT COUNT(*) FROM live_proxy_response WHERE auction_id=?",auction);
    }

    private void respond(long auction) {
        f.run(()->{f.app.respondToLiveProxy(auction);return null;});
    }

    private void makeDue(long auction) {
        f.db.update("UPDATE live_proxy_response SET due_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE auction_id=?",auction);
    }

    private long tenSecondDeadline(long auction,long started) {
        long scheduled=due(auction);
        require(scheduled>=started+10000 && scheduled<=f.db.now()+10000,
                "Response must be scheduled ten seconds from the database clock");
        return scheduled;
    }

    private void waitUntil(long time) throws InterruptedException {
        Thread.sleep(Math.max(0L,time-f.db.now()));
    }

    private void verifyRestartedDeadline(long auction,long oldDue,long actionStart,long manualCount) throws InterruptedException {
        long due=tenSecondDeadline(auction,actionStart);
        require(due>oldDue,"The accepted bid must restart the response delay");
        waitUntil(oldDue);
        require(f.db.now()<due,"Test missed the interval between the two deadlines");
        respond(auction);
        eq(bids(auction),manualCount);
        waitUntil(due+10);
        respond(auction);
        eq(bids(auction),manualCount+1);
    }

    private void realDelayAndRestart() throws Exception {
        long auction=fixture.lot(), started=f.db.now();
        authorize(auction,f.buyerToken,"200",true);
        long scheduled=tenSecondDeadline(auction,started);
        eq(bids(auction),0L);
        eq(f.db.one("SELECT current_price FROM auc_auction WHERE auction_id=?",auction).get("current_price"),"100.00");
        respond(auction);
        eq(bids(auction),0L);

        // A fresh service instance has no in-memory timer or captured price to recover.
        LiveProxyBids restarted=new LiveProxyBids();
        restarted.db=f.db;restarted.orders=f.mapper;restarted.guard=fixture.proxy.guard;restarted.agreements=fixture.proxy.agreements;
        set(f.app,"liveProxyBids",restarted);
        set(f.auctions,"liveProxyBids",restarted);
        fixture.proxy=restarted;
        long timeout=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        while(bids(auction)==0 && System.nanoTime()<timeout) {
            respond(auction);
            // Allow for a statement crossing the exact due millisecond, without permitting early work.
            if(f.db.now()<scheduled)eq(bids(auction),0L);
            if(bids(auction)>0)require(f.db.now()>=scheduled,"Proxy bid ran before its ten-second deadline");
            if(bids(auction)==0)Thread.sleep(80);
        }
        eq(bids(auction),1L);
        fixture.price(auction,"110.00",f.buyer);
        eq(pending(auction),0L);
        respond(auction);
        eq(bids(auction),1L);
        f.auctionAction(auction,"hammer");
    }

    private void manualBidReschedules() throws Exception {
        long auction=fixture.lot();
        authorize(auction,f.buyerToken,"200",true);
        long firstDue=due(auction);
        Thread.sleep(1200);
        long actionStart=f.db.now();
        Map<String,Object> manual=f.run(()->f.app.bid(f.otherToken,auction,map("amount","150"),""));
        eq(manual.get("status"),"leading");
        fixture.price(auction,"150.00",f.other);
        respond(auction);
        fixture.price(auction,"150.00",f.other);
        long existingDue=due(auction);
        denied(()->f.run(()->f.app.bid(f.buyerToken,auction,map("amount","150"),"")));
        eq(due(auction),existingDue);
        verifyRestartedDeadline(auction,firstDue,actionStart,1);
        fixture.price(auction,"160.00",f.buyer);
        f.auctionAction(auction,"hammer");
    }

    private void cancelAndChange() throws Exception {
        long auction=fixture.lot();
        authorize(auction,f.buyerToken,"300",true);
        long originalDue=due(auction);
        Thread.sleep(80);
        authorize(auction,f.buyerToken,"300",true);
        require(due(auction)>originalDue,"Saving an active instruction must restart the documented delay");
        eq(f.db.count("SELECT priority_seq FROM live_proxy_bid WHERE auction_id=? AND user_id=?",auction,f.buyer),1L);
        authorize(auction,f.buyerToken,"300",false);
        eq(pending(auction),0L);respond(auction);eq(bids(auction),0L);
        authorize(auction,f.buyerToken,"200",true);
        authorize(auction,f.otherToken,"180",true);
        // Lower the original top cap while both instructions are still waiting.
        authorize(auction,f.buyerToken,"120",true);
        eq(bids(auction),0L);makeDue(auction);respond(auction);
        fixture.price(auction,"130.00",f.other);
        eq(bids(auction),1L);
        f.auctionAction(auction,"hammer");
    }

    private void concurrentWorkers() throws Exception {
        long auction=fixture.lot();
        authorize(auction,f.buyerToken,"200",true);makeDue(auction);
        ExecutorService workers=Executors.newFixedThreadPool(2);
        CountDownLatch start=new CountDownLatch(1);
        try {
            Future<?> first=workers.submit(()->{await(start);respond(auction);});
            Future<?> second=workers.submit(()->{await(start);respond(auction);});
            start.countDown();first.get(20,TimeUnit.SECONDS);second.get(20,TimeUnit.SECONDS);
        } finally {workers.shutdownNow();}
        eq(bids(auction),1L);eq(pending(auction),0L);
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='bid' AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.auctionId'))=?",f.room,Long.toString(auction)),1L);
        f.auctionAction(auction,"hammer");
    }

    private void rollbackAndRetry() {
        long auction=fixture.lot();
        f.tx.execute(status->{authorize(auction,f.buyerToken,"200",true);status.setRollbackOnly();return null;});
        eq(pending(auction),0L);
        eq(f.db.count("SELECT COUNT(*) FROM live_proxy_bid WHERE auction_id=?",auction),0L);
        authorize(auction,f.buyerToken,"200",true);makeDue(auction);
        f.tx.execute(status->{f.app.respondToLiveProxy(auction);eq(bids(auction),1L);status.setRollbackOnly();return null;});
        eq(bids(auction),0L);eq(pending(auction),1L);
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='bid' AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.auctionId'))=?",f.room,Long.toString(auction)),0L);
        respond(auction);eq(bids(auction),1L);eq(pending(auction),0L);
        f.auctionAction(auction,"hammer");
    }

    private void pauseResumeAndDeadline() {
        long auction=fixture.lot();
        authorize(auction,f.buyerToken,"200",true);
        f.auctionAction(auction,"pause");eq(pending(auction),0L);
        respond(auction);eq(bids(auction),0L);
        long resumed=f.db.now();
        f.auctionAction(auction,"resume");
        tenSecondDeadline(auction,resumed);
        respond(auction);eq(bids(auction),0L);makeDue(auction);respond(auction);
        eq(bids(auction),1L);
        f.run(()->f.app.bid(f.otherToken,auction,map("amount","120"),""));
        eq(pending(auction),1L);
        f.auctionAction(auction,"hammer");eq(pending(auction),0L);
        respond(auction);eq(bids(auction),2L);

        long expired=fixture.lot();
        authorize(expired,f.buyerToken,"200",true);makeDue(expired);
        f.db.update("UPDATE auc_auction SET end_time=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE auction_id=?",expired);
        respond(expired);eq(bids(expired),0L);eq(pending(expired),0L);

        long failed=fixture.lot();
        authorize(failed,f.buyerToken,"200",true);
        f.auctionAction(failed,"fail");eq(pending(failed),0L);respond(failed);eq(bids(failed),0L);
    }

    private void ordinaryAuction() {
        long auction=fixture.lot();
        f.db.update("UPDATE auc_auction SET rule_snapshot='{}' WHERE auction_id=?",auction);
        f.run(()->f.app.bid(f.buyerToken,auction,map("amount","110"),""));
        eq(bids(auction),1L);eq(pending(auction),0L);respond(auction);eq(bids(auction),1L);
        f.auctionAction(auction,"fail");
    }

    private void linkedStoreAuction() throws InterruptedException {
        long aid=f.ordinaryLot("offset","100",LiveFlowChecks.PLAIN_TERMS);
        f.db.update("INSERT INTO live_room_auction_link(room_id,auction_id,market_link) VALUES(?,?,1)",f.room,aid);
        f.reserve(aid,f.buyerToken);
        f.reserve(aid,f.otherToken);
        Map<String,Object> instruction=map("sourceRoomId",f.room,"active",true,"revision",0,"accepted",true,"maximum","200","termsVersion",fixture.version);
        eq(f.app.liveProxy(f.buyerToken,aid,f.room).get("instruction"),null);
        f.run(()->f.app.configureLiveProxy(f.buyerToken,aid,instruction,""));
        fixture.respondDue(aid);
        fixture.price(aid,"110.00",f.buyer);
        eq(f.db.count("SELECT COUNT(*) FROM auc_shop_bid_origin o JOIN auc_bid b ON b.bid_id=o.bid_id WHERE b.auction_id=? AND o.room_id=?",aid,f.room),1L);
        f.run(()->f.app.bid(f.otherToken,aid,map("amount","140")));
        long firstDue=due(aid);
        Thread.sleep(1200);
        f.run(()->f.app.bid(f.buyerToken,aid,map("amount","150")));
        long actionStart=f.db.now();
        f.run(()->f.app.bid(f.otherToken,aid,map("amount","160")));
        verifyRestartedDeadline(aid,firstDue,actionStart,4);
        fixture.price(aid,"170.00",f.buyer);
        f.run(()->f.app.bid(f.otherToken,aid,map("amount","180")));
        f.db.update("DELETE FROM live_room_auction_link WHERE room_id=? AND auction_id=?",f.room,aid);
        fixture.respondDue(aid);
        fixture.price(aid,"180.00",f.other);
        f.run(()->f.app.configureLiveProxy(f.buyerToken,aid,map("active",false,"revision",1),""));
        eq(((Map<?,?>)f.app.liveProxy(f.buyerToken,aid).get("instruction")).get("active"),0);
    }

    private static void await(CountDownLatch latch) {
        try {latch.await();} catch(InterruptedException ex) {Thread.currentThread().interrupt();throw new IllegalStateException(ex);}
    }
}
