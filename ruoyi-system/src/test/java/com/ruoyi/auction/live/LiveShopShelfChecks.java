package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Persistent shop shelves, using rollback-only local inventory and synthetic balance payments. */
public class LiveShopShelfChecks {
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))throw new IllegalArgumentException("Local test database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
        LiveShop shop=new LiveShop();shop.db=f.db;shop.live=f.live;shop.app=f.app;shop.orders=f.mapper;
        f.tx.execute(tx->{try{
            long merchant=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Shelf test store','approved')",f.host);
            long otherMerchant=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Other shelf test store','approved')",f.other);
            long goods=LiveShopChecks.goods(f,merchant,"normal","approved");
            f.db.update("UPDATE auc_goods SET stock=20 WHERE goods_id=?",goods);
            for(int i=0;i<104;i++)LiveShopChecks.goods(f,merchant,"normal","approved");
            long foreign=LiveShopChecks.goods(f,otherMerchant,"normal","approved");
            long auction=LiveShopChecks.goods(f,merchant,"auction","approved");
            long pending=LiveShopChecks.goods(f,merchant,"normal","pending");
            long hidden=LiveShopChecks.goods(f,merchant,"normal","approved");f.db.update("UPDATE auc_goods SET storefront_hidden=1 WHERE goods_id=?",hidden);
            long sold=LiveShopChecks.goods(f,merchant,"normal","approved");f.db.update("UPDATE auc_goods SET stock=0 WHERE goods_id=?",sold);
            long off=LiveShopChecks.goods(f,merchant,"normal","approved");f.db.update("UPDATE auc_goods SET status='off_sale' WHERE goods_id=?",off);
            denied(()->shop.importGoods(f.room,null));denied(()->shop.importGoods(f.room,f.buyerToken));
            Map<String,Object> imported=shop.importGoods(f.room,f.hostToken);eq(imported.get("added"),105);eq(imported.get("total"),105);
            eq(shop.importGoods(f.room,f.hostToken).get("added"),0);
            eq(shop.goods(f.room,null,false,1,"").get("total"),105);
            eq(((List<?>)shop.goods(f.room,null,false,1,"").get("rows")).size(),20);
            eq(((List<?>)shop.goods(f.room,null,false,6,"").get("rows")).size(),5);
            for(long invalid:Arrays.asList(foreign,auction,pending,hidden,sold,off))eq(f.db.count("SELECT COUNT(*) FROM live_shop_goods WHERE room_id=? AND goods_id=?",f.room,invalid),0);
            long extra=LiveShopChecks.goods(f,merchant,"normal","approved");shop.attach(f.room,f.hostToken,map("goodsId",extra,"enabled",true));
            eq(shop.goods(f.room,null,false,1,"").get("total"),106);
            long address=f.db.insert("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,province,city,district,detail,is_default) VALUES(?,'Shelf test','13800000000','北京市','北京市','朝阳区','测试，不发货',1)",f.buyer);
            Map<String,Object> body=map("addressId",address,"items",Arrays.asList(map("goodsId",goods,"quantity",1)),"quotedTotal","10.00");
            for(String mode:Arrays.asList("appraisal","auction","shop"))for(String status:Arrays.asList("preview","live","ended")){
                f.db.update("UPDATE live_room SET mode=?,status=? WHERE id=?",mode,status,f.room);
                String key=UUID.randomUUID().toString();long oid=id(shop.purchase(f.room,f.buyerToken,key,body).get(0).get("orderId"));
                eq(shop.purchase(f.room,f.buyerToken,key,body).get(0).get("orderId"),oid);
                f.app.createPayment(f.buyerToken,oid,map("channel","balance"));
                eq(f.db.one("SELECT status FROM auc_order WHERE order_id=?",oid).get("status"),"pending_shipment");
                eq(f.db.count("SELECT COUNT(*) FROM live_room r WHERE r.id=? AND "+LiveShop.publicRooms("r"),f.room),1);
                require(contains(f.live.storeRooms(merchant),f.room),"Seller's store must link to their room");
                require(!contains(f.live.storeRooms(otherMerchant),f.room),"Other store must not link to this room");
            }
            eq(f.db.one("SELECT stock FROM auc_goods WHERE goods_id=?",goods).get("stock"),11);
            eq(f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.buyer).get("balance"),"9910.00");
            eq(f.live.view(f.room,null,false).get("shopCount"),106);
            require(Boolean.TRUE.equals(f.live.view(f.room,null,false).get("shopAvailable")),"Approved store is available");
            shop.feature(f.room,f.hostToken,map("goodsId",goods));
            shop.attach(f.room,f.hostToken,map("goodsId",extra,"enabled",false));
            shop.attach(f.room,f.hostToken,map("goodsId",extra,"enabled",true));
            for(String state:Arrays.asList("draft","cancelled")){
                f.db.update("UPDATE live_room SET status=? WHERE id=?",state,f.room);
                denied(()->shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),body));
                denied(()->shop.goods(f.room,null,false,1,""));
                require(!contains(f.live.rooms(false),f.room)&&!contains(f.live.storeRooms(merchant),f.room),"Private/archive rooms must remain hidden");
                if("draft".equals(state))eq(shop.importGoods(f.room,f.hostToken).get("added"),0);
                else {denied(()->shop.importGoods(f.room,f.hostToken));denied(()->shop.feature(f.room,f.hostToken,map("goodsId",goods)));denied(()->shop.attach(f.room,f.hostToken,map("goodsId",extra,"enabled",true)));}
            }
            f.db.update("UPDATE live_room SET status='ended' WHERE id=?",f.room);
            f.db.update("UPDATE auc_merchant SET status='rejected' WHERE merchant_id=?",merchant);
            eq(shop.goods(f.room,null,false,1,"").get("total"),0);
            denied(()->shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),body));
            require(!contains(f.live.rooms(false),f.room)&&!contains(f.live.storeRooms(merchant),f.room),"Suspended store must not expose an offline shelf");
            require(!LiveShop.available(f.db,f.live.room(f.room,false)),"Suspended store unavailable");
            f.db.update("UPDATE auc_merchant SET status='approved' WHERE merchant_id=?",merchant);
            f.db.update("UPDATE live_room SET host_user_id=? WHERE id=?",f.other,f.room);
            eq(shop.goods(f.room,null,false,1,"").get("total"),0);
            require(!contains(f.live.rooms(false),f.room),"Stale seller links must not keep offline room public");
            denied(()->shop.importGoods(f.room,f.hostToken));
            eq(shop.importGoods(f.room,f.otherToken).get("added"),1);
            eq(shop.goods(f.room,null,false,1,"").get("total"),1);
            require(contains(f.live.storeRooms(otherMerchant),f.room)&&!contains(f.live.storeRooms(merchant),f.room),"Reassigned room follows current seller only");
            // Newer offline shelves must not displace an older active room from a bounded public list.
            for(int i=0;i<101;i++){
                long past=f.db.insert("INSERT INTO live_room(title,host_user_id,mode,status) VALUES('Shelf history',?,'shop','ended')",f.other);
                f.db.update("INSERT INTO live_shop_goods(room_id,goods_id) VALUES(?,?)",past,foreign);
            }
            f.db.update("UPDATE live_room SET status='live' WHERE id=?",f.room);
            require(contains(f.live.rooms(false),f.room)&&contains(f.live.storeRooms(otherMerchant),f.room),"Newer ended shelves displaced an active room");
            System.out.println("PASS: 106-item scoped shelves, idempotent bulk import, pagination, all 9 mode/status checkout paths, balance/stock/idempotency, private/archive/closed-store guards, public/store discovery and reassignment isolation");
        }finally{tx.setRollbackOnly();}return null;});
    }
    static boolean contains(List<Map<String,Object>> rows,long rid){return rows.stream().anyMatch(row->id(row.get("id"))==rid);}
}
