package com.ruoyi.auction.live;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.auction.live.LiveRules.*;

/** Explicit, isolated MySQL check of the push trigger: a room version bump reaches the socket listener only after
 * commit, never on rollback, at once without a transaction, and for every statement form the live module uses.
 * Uses one synthetic ended room and removes it afterwards.
 */
public class LivePushChecks {
    static final AtomicInteger pushes=new AtomicInteger();
    public static class Listener {@TransactionalEventListener(fallbackExecution=true) public void changed(LiveStore.RoomChanged event){pushes.incrementAndGet();}}
    static void eq(Object a,Object b){if(!String.valueOf(a).equals(String.valueOf(b)))throw new AssertionError(a+" != "+b);}
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Only the isolated hanyi_live_test database on loopback:33628 is permitted");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        for(String sql:Arrays.asList("UPDATE live_room SET version=version+1 WHERE id=?","UPDATE live_room SET version=version+1 WHERE status='live' AND id<>?",
                "UPDATE live_room SET version=version+1 WHERE status IN ('preview','live')","UPDATE live_room SET active_auction_id=NULL,version=version+1 WHERE id=? AND active_auction_id=?",
                "UPDATE live_room SET title=?,title_en=?,host_user_id=?,cover=?,free_daily_limit=?,free_seconds=?,version=version+1 WHERE id=?",
                "UPDATE live_room r JOIN live_lot l ON l.room_id=r.id SET r.version=r.version+1 WHERE l.auction_id=?"))require(LiveStore.bumpsRoom(sql),"未识别直播间版本更新："+sql);
        for(String sql:Arrays.asList("UPDATE auc_auction SET status='paused',version=version+1 WHERE auction_id=?","UPDATE live_room SET status='live',started_at=CURRENT_TIMESTAMP(3) WHERE id=?",
                "SELECT version FROM live_room WHERE id=?","UPDATE live_roomx SET version=version+1"))require(!LiveStore.bumpsRoom(sql),"误判为直播间版本更新："+sql);
        DriverManagerDataSource source=new DriverManagerDataSource(args[0],"root","");source.setDriverClassName("com.mysql.cj.jdbc.Driver");
        try(AnnotationConfigApplicationContext spring=new AnnotationConfigApplicationContext()) {
            spring.registerBean(TransactionalEventListenerFactory.class);spring.registerBean(Listener.class);spring.registerBean(LiveStore.class,()->new LiveStore(source));spring.refresh();
            LiveStore db=spring.getBean(LiveStore.class);TransactionTemplate tx=new TransactionTemplate(new DataSourceTransactionManager(source));
            long rid=db.insert("INSERT INTO live_room(title,host_user_id,mode,status) VALUES('推送检查',0,'auction','ended')"),aid=-rid;
            String bump="UPDATE live_room SET version=version+1 WHERE id=?",version="SELECT version FROM live_room WHERE id=?";
            try {
                tx.execute(s->{db.update(bump,rid);db.update(bump,rid);eq(pushes.get(),0);return null;});eq(pushes.get(),2);
                tx.execute(s->{db.update(bump,rid);s.setRollbackOnly();return null;});eq(pushes.get(),2);
                db.update(bump,rid);eq(pushes.get(),3);
                db.update(bump,-rid);db.update("UPDATE live_room SET title=title WHERE id=?",rid);eq(pushes.get(),3);
                db.update("INSERT INTO live_lot(auction_id,room_id) VALUES(?,?)",aid,rid);
                LiveAuctionGuard guard=new LiveAuctionGuard();guard.db=db;long before=db.count(version,rid);
                tx.execute(s->{guard.settled(map("auctionId",aid,"ruleSnapshot","{\"channel\":\"live\"}"));eq(pushes.get(),3);return null;});
                eq(pushes.get(),4);eq(db.count(version,rid),before+1);
                guard.settled(map("auctionId",aid,"ruleSnapshot","{}"));eq(pushes.get(),4);eq(db.count(version,rid),before+1);
            } finally {db.update("DELETE FROM live_lot WHERE auction_id=?",aid);db.update("DELETE FROM live_room WHERE id=?",rid);}
        }
        System.out.println("PASS: every room version statement recognised, push only after commit, none on rollback or unmatched rows, immediate without a transaction, live-only settlement bump (synthetic room removed)");
    }
}
