package com.ruoyi.auction.live;

import java.time.LocalDateTime;
import java.util.Map;
import com.ruoyi.auction.service.AuctionAdminService;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
import static com.ruoyi.auction.live.LiveRules.map;

public class AuctionRestartChecks {
    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))
            throw new IllegalArgumentException("Isolated test database required");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger("ROOT")).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveFlowChecks f = new LiveFlowChecks();
        f.setup(args[0]);
        AuctionAdminService admin = new AuctionAdminService();
        set(admin, "mapper", f.mapper);
        f.tx.executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            long merchant = f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'recovery test','approved')",f.host);
            long goods = LiveShopChecks.goods(f,merchant,"auction","approved");
            long id = f.db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status) VALUES(?,100,100,5,10,NOW(),NOW(),'cancelled')",goods);
            LocalDateTime start = LocalDateTime.now().plusDays(1).withNano(0), end = start.plusDays(2);
            Map<String,Object> body = map("action","restart","expectedVersion",0,"startTime",start.toString(),"endTime",end.toString());
            Runnable restart = () -> admin.action("auctions",id,body,"fixture");
            body.put("startTime",end.toString()); denied(restart);
            body.put("startTime",start.toString());
            body.put("expectedVersion",99); denied(restart);
            body.put("expectedVersion",0);
            for (String state : new String[]{"success","failed","running","preview"}) {
                f.db.update("UPDATE auc_auction SET status=? WHERE auction_id=?",state,id);
                denied(restart);
            }
            f.db.update("UPDATE auc_auction SET status='cancelled' WHERE auction_id=?",id);
            f.db.update("UPDATE auc_goods SET storefront_hidden=1 WHERE goods_id=?",goods);
            denied(restart);
            f.db.update("UPDATE auc_goods SET storefront_hidden=0 WHERE goods_id=?",goods);
            f.db.update("INSERT INTO auc_deposit(auction_id,user_id,amount,status) VALUES(?,?,10,'released')",id,f.buyer);
            denied(restart);
            f.db.update("DELETE FROM auc_deposit WHERE auction_id=?",id);
            f.db.update("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no) VALUES(?,?,105,UUID())",id,f.buyer);
            denied(restart);
            f.db.update("DELETE FROM auc_bid WHERE auction_id=?",id);
            f.db.update("INSERT INTO live_proxy_bid(auction_id,user_id,maximum,terms_version) VALUES(?,?,110,'test')",id,f.buyer);
            denied(restart);
            f.db.update("DELETE FROM live_proxy_bid WHERE auction_id=?",id);
            f.db.update("INSERT INTO auc_order(order_no,user_id,merchant_id,auction_id,goods_amount,pay_amount,address_snapshot) VALUES(UUID(),?,?,?,100,100,'{}')",f.buyer,merchant,id);
            denied(restart);
            f.db.update("DELETE FROM auc_order WHERE auction_id=?",id);
            restart.run();
            eq(f.db.count("SELECT COUNT(*) FROM auc_auction WHERE auction_id=? AND goods_id=? AND status='preview' AND start_time=? AND end_time=? AND original_end_time=end_time AND version=1 AND current_price=100 AND deposit_amount=10",id,goods,start,end),1L);
            denied(restart);
        });
        System.out.println("PASS cancelled auction restart, schedule, repeat/stale requests, stock visibility and transaction-history guards");
    }
}
