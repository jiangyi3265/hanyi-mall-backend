package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Synthetic lifecycle checks; only the isolated loopback database is accepted. No RTC/payment calls. */
public class LiveFixedRoomChecks {
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback test database required");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
        f.tx.execute(tx->{try{
            long rid=f.room;
            denied(()->f.live.control(rid,f.hostToken,false,"test",map("action","end")));
            denied(()->f.live.control(rid,f.hostToken,false,"test",map("action","switch","mode","shop","clearQueue",true)));
            denied(()->f.live.control(rid,f.hostToken,false,"test",map("action","archive")));
            denied(()->f.live.control(rid,f.buyerToken,false,"test",map("action","start")));
            denied(()->f.live.control(rid,null,true,"test",map("action","archive")));
            eq(f.live.room(rid,false).get("status"),"live");
            f.live.control(rid,f.hostToken,false,"test",map("action","settings","free_enabled",true,"cohost_enabled",true));
            f.live.control(rid,null,true,"test",map("action","end"));
            denied(()->f.live.control(rid,f.hostToken,false,"test",map("action","restart")));
            denied(()->f.live.control(rid,f.hostToken,false,"test",map("action","start")));
            Map<String,Object> before=f.live.room(rid,false);
            f.live.control(rid,null,true,"test",map("action","restart"));
            Map<String,Object> reopened=f.live.room(rid,false);eq(reopened.get("status"),"preview");eq(reopened.get("id"),before.get("id"));eq(reopened.get("host_user_id"),before.get("host_user_id"));eq(reopened.get("title"),before.get("title"));eq(reopened.get("started_at"),null);eq(reopened.get("ended_at"),null);
            f.live.control(rid,f.hostToken,false,"test",map("action","start"));eq(f.live.room(rid,false).get("status"),"live");
            f.live.control(rid,null,true,"test",map("action","end"));
            // Every unfinished service, including asynchronous image appraisal, prevents archive.
            long entry=f.db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,amount,duration_seconds,product_snapshot) VALUES(?,?,'image',?,'reviewing',1,0,'{}')",rid,f.buyer,UUID.randomUUID().toString());
            for(String state:Arrays.asList("draft","payment_due","review_queue","reviewing","pending_payment","waiting","invited","connected","refunding")){
                f.db.update("UPDATE live_entry SET status=? WHERE id=?",state,entry);
                denied(()->f.live.control(rid,null,true,"test",map("action","archive")));
            }
            f.db.update("UPDATE live_entry SET status='completed' WHERE id=?",entry);
            long order=order(f);f.db.update("INSERT INTO live_shop_order(order_id,room_id) VALUES(?,?)",order,rid);
            for(String state:Arrays.asList("pending_payment","paid","pending_shipment","shipped","refunding")){
                f.db.update("UPDATE auc_order SET status=? WHERE order_id=?",state,order);
                denied(()->f.live.control(rid,null,true,"test",map("action","archive")));
            }
            f.db.update("UPDATE auc_order SET status='completed' WHERE order_id=?",order);
            f.db.update("INSERT INTO auc_order_settlement(order_id,order_no,merchant_id,seller_user_id,order_type,gross_amount,freight_amount,commission_base,commission_rate,commission_amount,net_amount) SELECT order_id,order_no,merchant_id,?,'normal',1,0,1,0,0,1 FROM auc_order WHERE order_id=?",f.host,order);
            denied(()->f.live.control(rid,null,true,"test",map("action","archive")));
            f.db.update("UPDATE auc_order_settlement SET status='settled' WHERE order_id=?",order);
            f.db.update("INSERT INTO live_refund(entry_id,order_id,payment_no,channel,amount,request_no,reason) VALUES(?,?,'local-test','balance',1,?,'local lifecycle check')",entry,order,"FIXED"+entry);
            denied(()->f.live.control(rid,null,true,"test",map("action","archive")));
            f.db.update("UPDATE live_refund SET status='completed' WHERE entry_id=?",entry);
            // Preview/running/paused lots cannot be discarded, even if the room status is stale.
            f.live.control(rid,null,true,"test",map("action","restart"));
            denied(()->f.lot());
            f.room=id(f.live.saveRoom(null,map("title","历史拍品来源","title_en","Historical lot","host_user_id",f.host,"mode","auction"),"test").get("id"));
            long lot=f.lot();
            // Simulate a legacy lot attached before appraisal rooms became fixed.
            f.db.update("UPDATE live_lot SET room_id=? WHERE auction_id=?",rid,lot);
            f.room=rid;
            for(String state:Arrays.asList("preview","running","paused")){
                f.db.update("UPDATE auc_auction SET status=? WHERE auction_id=?",state,lot);
                denied(()->f.live.control(rid,null,true,"test",map("action","archive")));
            }
            f.db.update("UPDATE auc_auction SET status='failed' WHERE auction_id=?",lot);
            f.db.update("UPDATE live_room SET active_auction_id=? WHERE id=?",lot,rid);
            f.db.update("UPDATE auc_goods g JOIN auc_auction a ON g.goods_id=a.goods_id SET g.storefront_hidden=1 WHERE a.auction_id=?",lot);
            denied(()->f.app.auction(lot));
            eq(f.live.view(rid,null,true).get("auction"),null);
            eq(f.live.view(rid,null,false).get("auction"),null);
            f.live.control(rid,null,true,"test",map("action","hide_plaza"));
            eq(f.live.room(rid,false).get("plazaHidden"),true);
            f.live.control(rid,null,true,"test",map("action","show_plaza"));
            eq(f.live.room(rid,false).get("plazaHidden"),false);
            f.db.update("INSERT INTO live_deposit_order(order_id,auction_id,user_id,amount,accepted_rules,request_no) VALUES(?,?,?,1,'{}',?)",order,lot,f.buyer,"FIXEDDEPOSIT"+order);
            denied(()->f.live.control(rid,null,true,"test",map("action","archive")));
            f.db.update("UPDATE live_deposit_order SET status='refunded' WHERE order_id=?",order);
            f.db.update("INSERT INTO auc_deposit(auction_id,user_id,amount,status) VALUES(?,?,1,'frozen')",lot,f.buyer);
            denied(()->f.live.control(rid,null,true,"test",map("action","archive")));
            f.db.update("UPDATE auc_deposit SET status='refunded' WHERE auction_id=?",lot);
            f.live.control(rid,null,true,"test",map("action","archive"));eq(f.live.room(rid,false).get("status"),"cancelled");
            eq(f.db.count("SELECT COUNT(*) FROM live_entry WHERE id=?",entry),1L);eq(f.db.count("SELECT COUNT(*) FROM auc_order WHERE order_id=?",order),1L);
            require(f.live.rooms(false).stream().noneMatch(r->id(r.get("id"))==rid),"Archived room leaked to public list");
            denied(()->f.live.view(rid,f.buyerToken,false));denied(()->f.live.control(rid,null,true,"test",map("action","start")));
            denied(()->f.live.control(rid,null,true,"test",map("action","restart")));
            LiveRecords records=new LiveRecords();records.db=f.db;records.live=f.live;
            eq(records.admin("rooms",Map.of("status","cancelled","roomId",String.valueOf(rid))).get("total"),1L);
            eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=? AND action='archive'",rid),1L);
            // Existing shopping/auction host lifecycle remains available.
            for(String mode:Arrays.asList("shop","auction")){
                long ordinary=id(f.live.saveRoom(null,map("title","普通房","title_en","Ordinary room","host_user_id",f.host,"mode",mode),"test").get("id"));
                f.live.control(ordinary,f.hostToken,false,"test",map("action","start"));
                f.live.control(ordinary,f.hostToken,false,"test",map("action","end"));eq(f.live.room(ordinary,false).get("status"),"ended");
                denied(()->f.live.control(ordinary,null,true,"test",map("action","restart")));
            }
            System.out.println("PASS: fixed expert host permissions, administrator restart preserving room ID, host start after reopen, unfinished image/live service protection, commerce order and settlement protection, refund/deposit/active-lot protection, soft archive history retention/public visibility/audit/filter, and unchanged ordinary host end controls");
            return null;
        }finally{tx.setRollbackOnly();}});
    }
    private static long order(LiveFlowChecks f){return f.db.insert("INSERT INTO auc_order(order_no,user_id,merchant_id,order_type,status,goods_amount,pay_amount,address_snapshot) VALUES(?,?,?,'normal','pending_payment',1,1,'{}')","FIXED"+UUID.randomUUID().toString().replace("-",""),f.buyer,com.ruoyi.auction.service.PlatformShop.merchantId(f.mapper));}
}
