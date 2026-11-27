package com.ruoyi.auction.live;

import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.common.exception.ServiceException;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.auction.live.LiveRules.*;

/** Accepted bids use the common service entry point. Fixtures are synthetic and removed after the check. */
public final class LiveBidEventChecks
{
    public static class Listener {
        static final AtomicInteger pushes = new AtomicInteger();
        @TransactionalEventListener(fallbackExecution=true)
        public void changed(LiveStore.RoomChanged event) { pushes.incrementAndGet(); }
    }
    private LiveStore db;
    private AuctionMapper mapper;
    private AuctionAppService app;
    private LiveAuctionGuard guard;
    private LiveService live;
    private TransactionTemplate tx;
    private final List<Long> users = new ArrayList<>();
    private final List<Long> goods = new ArrayList<>();
    private final List<Long> auctions = new ArrayList<>();
    private final List<Long> rooms = new ArrayList<>();
    private long merchant;

    public static void main(String[] args) throws Exception
    {
        if (args.length != 1 || !args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))
            throw new IllegalArgumentException("Only isolated loopback:33628/hanyi_live_test is permitted");
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        ((ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        DriverManagerDataSource source = new DriverManagerDataSource(args[0], "root", "");
        source.setDriverClassName("com.mysql.cj.jdbc.Driver");
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext())
        {
            context.registerBean(TransactionalEventListenerFactory.class);
            context.registerBean(Listener.class);
            context.registerBean(LiveStore.class, () -> new LiveStore(source));
            context.refresh();
            LiveBidEventChecks test = new LiveBidEventChecks();
            test.db = context.getBean(LiveStore.class);
            test.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setMapperLocations(new ClassPathResource("mapper/auction/AuctionMapper.xml"));
            test.mapper = new SqlSessionTemplate(factory.getObject()).getMapper(AuctionMapper.class);
            test.guard = new LiveAuctionGuard(); test.guard.db = test.db; test.guard.enabled = true;
            test.app = new AuctionAppService();
            set(test.app, "mapper", test.mapper); set(test.app, "liveAuctionGuard", test.guard); set(test.app, "liveStore", test.db);
            LiveProxyBids proxy = new LiveProxyBids(); proxy.db = test.db; proxy.orders = test.mapper; proxy.guard = test.guard;
            set(test.app, "liveProxyBids", proxy);
            test.live = new LiveService(); test.live.db = test.db; test.live.app = test.app; set(test.live, "enabled", true);
            try { test.check(); }
            finally { test.cleanup(); }
        }
        System.out.println("PASS: shared live/storefront bids and proxy responses create one masked room event per accepted bid; committed events trigger pushes after commit; replays, rejected bids, rollback and competing requests produce no duplicate/phantom events; ordinary auctions and other rooms remain isolated; address save/edit quotes use the explicitly selected address; incremental events drain bursts across 80-row pages without skipped bids; synthetic fixtures removed");
    }

    private void check() throws Exception
    {
        long host = user("事件主播"), buyer = user("李明"), rival = user("王先生"), third = user("陈收藏家");
        String buyerToken = token(buyer), rivalToken = token(rival), thirdToken = token(third);
        merchant = db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Bid event fixture','approved')", host);
        long room = room(host), otherRoom = room(host);
        long auction = auction(true);
        db.update("INSERT INTO live_lot(auction_id,room_id) VALUES(?,?)", auction, room);
        db.update("UPDATE live_room SET active_auction_id=? WHERE id=?", auction, room);
        for (long user : new long[] {buyer, rival, third}) {
            db.update("INSERT INTO live_verification(user_id,status,reference,operator) VALUES(?,'approved','synthetic test','test')", user);
            deposit(auction, user);
        }
        int before = Listener.pushes.get();
        Map<String,Object> first = tx.execute(status -> {
            Map<String,Object> result = app.bid(buyerToken, auction, map("amount", "110"));
            equal(Listener.pushes.get(), before);
            return result;
        });
        equal(Listener.pushes.get(), before + 1);
        equal(events(room), 1L);
        List<Map<String,Object>> visible = live.events(room, 0, null);
        equal(visible.size(), 1);
        Map<String,Object> payload = JSON.parseObject(visible.get(0).get("payload").toString());
        equal(payload.get("nickname"), "李***"); equal(payload.get("amount"), "110.00");
        equal(payload.get("currency"), "CNY"); equal(payload.get("bidId"), first.get("bidId")); equal(payload.get("automatic"), false);
        require(!payload.containsKey("userId") && !payload.containsKey("ip") && !payload.containsKey("maximum"), "Private bidder data in public event");
        long roomVersion = db.count("SELECT version FROM live_room WHERE id=?", room);
        tx.execute(status -> { guard.auditBid(mapper.lockAuctionById(auction), buyer, first, "127.0.0.1", false); return null; });
        equal(events(room), 1L); equal(db.count("SELECT version FROM live_room WHERE id=?", room), roomVersion);
        tx.execute(status -> app.bid(rivalToken, auction, map("amount", "120"), "127.0.0.1"));
        equal(events(room), 2L);
        rejected(() -> tx.execute(status -> app.bid(buyerToken, auction, map("amount", "120"))));
        equal(events(room), 2L);

        // A previously authorized proxy must publish its accepted response through the same event path.
        db.update("INSERT INTO live_proxy_bid(auction_id,user_id,maximum,active,terms_version,priority_seq) VALUES(?,?,200,1,'synthetic-only',1)", auction, rival);
        tx.execute(status -> app.bid(buyerToken, auction, map("amount", "130"), "127.0.0.1"));
        equal(events(room), 3L);
        tx.execute(status -> { app.respondToLiveProxy(auction); return null; });
        equal(events(room), 3L);
        respondDue(auction);
        equal(events(room), 4L);
        equal(db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND JSON_EXTRACT(payload,'$.automatic')=true", room), 1L);
        equal(db.one("SELECT current_price FROM auc_auction WHERE auction_id=?", auction).get("current_price"), "140.00");
        long beforeRollback = events(room); int pushesBeforeRollback = Listener.pushes.get();
        tx.execute(status -> {
            app.bid(buyerToken, auction, map("amount", "150"));
            equal(Listener.pushes.get(), pushesBeforeRollback);
            status.setRollbackOnly(); return null;
        });
        equal(events(room), beforeRollback); equal(Listener.pushes.get(), pushesBeforeRollback);
        equal(db.count("SELECT COUNT(*) FROM live_proxy_response WHERE auction_id=?", auction), 0L);
        equal(db.one("SELECT current_price FROM auc_auction WHERE auction_id=?", auction).get("current_price"), "140.00");

        ExecutorService pool = Executors.newFixedThreadPool(2); CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (String token : new String[] {buyerToken, thirdToken}) results.add(pool.submit(() -> {
                start.await();
                try { tx.execute(status -> app.bid(token, auction, map("amount", "150"))); return true; }
                catch (ServiceException rejected) { return false; }
            }));
            start.countDown(); int successes = 0;
            for (Future<Boolean> result : results) if (result.get(20, TimeUnit.SECONDS)) successes++;
            equal(successes, 1);
        } finally { pool.shutdownNow(); }
        equal(events(room), 5L);
        respondDue(auction);
        equal(events(room), 6L);
        equal(db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=?", auction), events(room));
        equal(db.count("SELECT COUNT(DISTINCT bid_id) FROM live_event WHERE room_id=? AND kind='bid'", room), events(room));
        equal(events(otherRoom), 0L);
        equal(live.events(room, id(visible.get(0).get("id")), null).size(), 5);
        long ordinary = auction(false); deposit(ordinary, buyer);
        tx.execute(status -> app.bid(buyerToken, ordinary, map("amount", "110")));
        equal(db.count("SELECT COUNT(*) FROM live_event WHERE JSON_UNQUOTE(JSON_EXTRACT(payload,'$.auctionId'))=?", Long.toString(ordinary)), 0L);
        checkAddressSelection(token(host), buyerToken, auction);
        checkBidBackfill(room,otherRoom,auction,buyer,rival);
        checkIncrementalEvents(room);
    }

    private void checkBidBackfill(long room,long otherRoom,long auction,long buyer,long rival) throws Exception
    {
        List<Long> historical=new ArrayList<>();
        for(int i=0;i<8;i++) {
            long uid=i%2==0?buyer:rival;
            long bid=db.insert("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no,status,created_at) VALUES(?,?,?,?,?,'2026-11-07 12:13:21')",
                auction,uid,460+i*80,"HIST"+UUID.randomUUID().toString().replace("-",""),i==7?"won":"outbid");
            historical.add(bid);
            db.update("INSERT INTO live_audit(room_id,actor,action,subject_id,detail) VALUES(?,?,'bid',?,?)",
                room,"user:"+uid,bid,JSON.toJSONString(map("amount",460+i*80,"auctionId",auction)));
            if(i%2==1)db.update("INSERT INTO live_audit(room_id,actor,action,subject_id,detail) VALUES(?,?,'proxy_bid',?,'{}')",room,"user:"+uid,bid);
        }
        // Duplicate evidence must not duplicate events. Evidence from a different room must not qualify.
        db.update("INSERT INTO live_audit(room_id,actor,action,subject_id,detail) SELECT room_id,actor,action,subject_id,detail FROM live_audit WHERE action='bid' AND subject_id=?",historical.get(0));
        long mismatched=db.insert("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no,status) VALUES(?,?,1100,?,'outbid')",
            auction,buyer,"BAD"+UUID.randomUUID().toString().replace("-",""));
        db.update("INSERT INTO live_audit(room_id,actor,action,subject_id,detail) VALUES(?,?,'bid',?,?)",
            otherRoom,"user:"+buyer,mismatched,JSON.toJSONString(map("auctionId",auction)));
        long unaudited=db.insert("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no,status) VALUES(?,?,1180,?,'outbid')",
            auction,buyer,"NONE"+UUID.randomUUID().toString().replace("-",""));
        String sql=new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(System.getProperty("live.bid.backfill.sql",
            "deploy/database/migrations/20261108-live-bid-event-backfill.sql"))),java.nio.charset.StandardCharsets.UTF_8);
        List<Map<String,Object>> preserved=db.list("SELECT * FROM live_event WHERE room_id=? ORDER BY id",room);
        Map<String,Object> before=backfillProtectedState();
        long count=events(room);
        tx.execute(status->{db.jdbc.execute(sql);equal(events(room),count+8);status.setRollbackOnly();return null;});
        equal(events(room),count);
        tx.execute(status->{db.jdbc.execute(sql);return null;});
        equal(events(room),count+8);
        tx.execute(status->{db.jdbc.execute(sql);return null;});
        equal(events(room),count+8);
        equal(backfillProtectedState(),before);
        for(Map<String,Object> old:preserved)equal(db.one("SELECT * FROM live_event WHERE id=?",old.get("id")),old);
        for(int i=0;i<historical.size();i++) {
            long bid=historical.get(i);
            Map<String,Object> event=db.one("SELECT * FROM live_event WHERE room_id=? AND bid_id=?",room,bid);
            Map<String,Object> payload=JSON.parseObject(event.get("payload").toString());
            equal(payload.get("bidId"),bid);equal(payload.get("auctionId"),auction);
            equal(payload.get("nickname"),i%2==0?"李***":"王***");
            equal(payload.get("amount"),(460+i*80)+".00");equal(payload.get("currency"),"CNY");
            equal(payload.get("automatic"),i%2==1);equal(payload.get("historical"),true);
            require(payload.get("automatic") instanceof Boolean&&payload.get("historical") instanceof Boolean,"JSON booleans required");
            require(!payload.containsKey("userId")&&!payload.containsKey("ip"),"Private data in historical event");
            equal(event.get("created_at"),db.one("SELECT created_at FROM auc_bid WHERE bid_id=?",bid).get("created_at"));
        }
        equal(db.count("SELECT COUNT(*) FROM live_event WHERE bid_id IN (?,?)",mismatched,unaudited),0L);
    }

    private Map<String,Object> backfillProtectedState()
    {
        Map<String,Object> state=new LinkedHashMap<>();
        for(String table:new String[]{"auc_auction","auc_bid","auc_deposit","auc_user","auc_wallet_tx","auc_order","auc_payment"})
            state.put(table,db.list("SELECT * FROM "+table+" ORDER BY 1"));
        return state;
    }

    private void checkIncrementalEvents(long room)
    {
        long cursor=db.count("SELECT MAX(id) FROM live_event WHERE room_id=?",room);
        List<Long> expected=new ArrayList<>();
        for(int i=0;i<165;i++) {
            String kind=i%5==0?"bid":"chat";
            expected.add(db.insert("INSERT INTO live_event(room_id,kind,payload) VALUES(?,?,?)",room,kind,
                JSON.toJSONString(map("nickname","测试***","amount","110.00","text","事件分页测试"))));
        }
        db.insert("INSERT INTO live_event(room_id,kind,payload) VALUES(?,'chat_removed','{}')",room);
        List<Map<String,Object>> latest=live.events(room,0,null);
        equal(latest.size(),80);
        for(int i=0;i<latest.size();i++)equal(latest.get(i).get("id"),expected.get(expected.size()-1-i));

        List<Long> observed=new ArrayList<>();
        for(int page=0;page<3;page++) {
            List<Map<String,Object>> batch=live.events(room,cursor,null);
            equal(batch.size(),page<2?80:5);
            for(Map<String,Object> event:batch) {
                long eventId=id(event.get("id"));
                require(eventId>cursor,"Incremental events must be ascending");
                observed.add(eventId);cursor=eventId;
            }
        }
        equal(observed,expected);
        equal(live.events(room,cursor,null).size(),0);
    }

    private void checkAddressSelection(String newBuyerToken, String depositedBuyerToken, long auction)
    {
        rejected(() -> app.participation(newBuyerToken, auction, null));
        Map<String,Object> first = tx.execute(status -> app.saveAddress(newBuyerToken, null,
            map("receiverName", "测试收货人", "receiverPhone", "13900000101", "country", "CN",
                "province", "福建省", "city", "漳州市", "district", "漳浦县", "detail", "测试地址一", "isDefault", false)));
        long firstId = id(first.get("addressId"));
        equal(first.get("isDefault"), 1);
        equal(app.participation(newBuyerToken, auction, firstId).get("addressId"), firstId);
        Map<String,Object> secondBody = map("receiverName", "第二收货人", "receiverPhone", "13900000102", "country", "CN",
            "province", "浙江省", "city", "杭州市", "district", "西湖区", "detail", "测试地址二", "isDefault", false);
        Map<String,Object> second = tx.execute(status -> app.saveAddress(newBuyerToken, null, secondBody));
        long secondId = id(second.get("addressId"));
        equal(second.get("isDefault"), 0);
        equal(app.participation(newBuyerToken, auction, secondId).get("addressId"), secondId);
        equal(app.participation(newBuyerToken, auction, null).get("addressId"), firstId);
        secondBody.put("detail", "修改后的测试地址二");
        tx.execute(status -> app.saveAddress(newBuyerToken, secondId, secondBody));
        Map<String,Object> quote = app.participation(newBuyerToken, auction, secondId);
        equal(((Map<?,?>) quote.get("deliveryAddress")).get("detail"), "修改后的测试地址二");
        rejected(() -> tx.execute(status -> app.saveAddress(depositedBuyerToken, secondId, secondBody)));
        equal(app.participation(depositedBuyerToken, auction, null).get("depositPaid"), true);
    }

    private long user(String nickname) {
        long user = db.insert("INSERT INTO auc_user(phone,password_hash,nickname) VALUES(?,'disabled-test-login',?)", "test:" + UUID.randomUUID().toString().substring(0, 14), nickname);
        users.add(user); return user;
    }
    private String token(long user) throws Exception {
        String token = "bid-event-test-" + UUID.randomUUID();
        StringBuilder hash = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8))) hash.append(String.format("%02x", value));
        db.update("INSERT INTO auc_user_token(user_id,token_hash,expires_at) VALUES(?,?,DATE_ADD(NOW(),INTERVAL 1 HOUR))", user, hash.toString());
        return token;
    }
    private long room(long host) {
        long room = db.insert("INSERT INTO live_room(title,host_user_id,mode,status) VALUES('Bid event check',?,'auction','live')", host);
        rooms.add(room); return room;
    }
    private long auction(boolean live) {
        long goodsId = db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status) VALUES(?,'Bid event fixture','/profile/test.jpg',100,1,'auction','on_sale','approved')", merchant);
        goods.add(goodsId);
        long auction = db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status,rule_snapshot) VALUES(?,100,100,10,10,DATE_SUB(NOW(),INTERVAL 1 MINUTE),DATE_ADD(NOW(),INTERVAL 1 HOUR),'running',?)", goodsId, live ? "{\"channel\":\"live\"}" : "{}");
        auctions.add(auction); return auction;
    }
    private void deposit(long auction, long user) { db.update("INSERT INTO auc_deposit(auction_id,user_id,amount,status) VALUES(?,?,10,'frozen')", auction, user); }
    private long events(long room) { return db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='bid'", room); }
    private void cleanup() {
        tx.execute(status -> {
            for (long room : rooms) { db.update("DELETE FROM live_event WHERE room_id=?", room); db.update("DELETE FROM live_audit WHERE room_id=?", room); db.update("DELETE FROM live_lot WHERE room_id=?", room); db.update("DELETE FROM live_room WHERE id=?", room); }
            for (long auction : auctions) { db.update("DELETE FROM live_proxy_response WHERE auction_id=?", auction); db.update("DELETE FROM live_proxy_bid WHERE auction_id=?", auction); db.update("DELETE FROM auc_bid WHERE auction_id=?", auction); db.update("DELETE FROM auc_deposit WHERE auction_id=?", auction); db.update("DELETE FROM auc_auction WHERE auction_id=?", auction); }
            for (long goodsId : goods) db.update("DELETE FROM auc_goods WHERE goods_id=?", goodsId);
            if (merchant != 0) db.update("DELETE FROM auc_merchant WHERE merchant_id=?", merchant);
            for (long user : users) { db.update("DELETE FROM auc_address WHERE user_id=?", user); db.update("DELETE FROM live_verification WHERE user_id=?", user); db.update("DELETE FROM auc_user_token WHERE user_id=?", user); db.update("DELETE FROM auc_user WHERE user_id=?", user); }
            return null;
        });
    }
    private void respondDue(long auction) {
        db.update("UPDATE live_proxy_response SET due_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE auction_id=?", auction);
        tx.execute(status -> { app.respondToLiveProxy(auction); return null; });
    }
    private static void set(Object target, String name, Object value) throws Exception { Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value); }
    private static void equal(Object actual, Object expected) { if (!String.valueOf(actual).equals(String.valueOf(expected))) throw new AssertionError(actual + " != " + expected); }
    private static void rejected(Runnable action) { try { action.run(); } catch (ServiceException expected) { return; } throw new AssertionError("Expected rejected bid"); }
}
