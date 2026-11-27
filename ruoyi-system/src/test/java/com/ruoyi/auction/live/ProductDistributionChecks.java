package com.ruoyi.auction.live;

import com.ruoyi.auction.service.OrderSettlement;
import com.ruoyi.auction.service.PlatformShop;
import com.ruoyi.auction.service.ShopFunds;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Exercises supply-side editing, market placement and real order accounting against rollback-only fixtures. */
public class ProductDistributionChecks {
    public static void main(String[] args) throws Exception {
        if(args.length!=1 || !args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))
            throw new IllegalArgumentException("Local test database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
        f.tx.executeWithoutResult(tx->{try { check(f); } finally { tx.setRollbackOnly(); }});
        f.tx.executeWithoutResult(tx->{try { officialConsignment(f); } finally { tx.setRollbackOnly(); }});
        System.out.println("PASS: official room supplier consent, revocation, original auction, host isolation and commission");
        System.out.println("PASS: per-product settings, fallback and zero, personal-room market search, source-shop isolation, live purchase and auction referral, correct credits and idempotent snapshots");
    }

    private static Map<?,?> first(Map<String,Object> page) {
        return (Map<?,?>)((List<?>)page.get("rows")).get(0);
    }

    private static void officialConsignment(LiveFlowChecks f) {
        LiveShop shop=new LiveShop(); shop.db=f.db; shop.live=f.live; shop.app=f.app; shop.orders=f.mapper;
        LiveCatalogue lots=new LiveCatalogue(); lots.db=f.db; lots.live=f.live; lots.app=f.app; lots.orders=f.mapper;
        long store=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Consigning store','approved')",f.other);
        long platform=PlatformShop.merchantId(f.mapper);
        f.db.update("INSERT INTO live_official_room(room_id,merchant_id,created_by) VALUES(?,?,'test')",f.room,platform);
        f.db.update("UPDATE live_room SET mode='auction',status='live' WHERE id=?",f.room);
        long otherRoom=f.db.insert("INSERT INTO live_room(title,host_user_id,mode,status) VALUES('Another official room',?,'auction','preview')",f.host);
        f.db.update("INSERT INTO live_official_room(room_id,merchant_id,created_by) VALUES(?,?,'test')",otherRoom,platform);
        long goods=LiveShopChecks.goods(f,store,"auction","approved");
        f.db.update("UPDATE auc_goods SET distribution_rate=20 WHERE goods_id=?",goods);
        long auction=f.db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status) VALUES(?,100,100,1,5,NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),'running')",goods);
        String query=Long.toString(goods);
        eq(lots.goods(f.room,f.hostToken,1,query).get("total"),0);
        denied(()->shop.consign(goods,f.room,f.hostToken,true));
        denied(()->lots.storeAuctionLink(f.room,auction,f.hostToken,true,true));
        require(shop.consignmentRooms(goods,f.otherToken).stream().anyMatch(row->id(row.get("id"))==f.room),"Room missing from supplier form");
        shop.consign(goods,f.room,f.otherToken,true);shop.consign(goods,f.room,f.otherToken,true);
        eq(first(lots.goods(f.room,f.hostToken,1,query)).get("availability"),"consigned_link");
        eq(lots.goods(otherRoom,f.hostToken,1,query).get("total"),0);
        denied(()->lots.storeAuctionLink(otherRoom,auction,f.hostToken,true,true));
        denied(()->lots.attach(f.room,f.hostToken,map("auctionId",auction)));
        lots.storeAuctionLink(f.room,auction,f.hostToken,true);
        eq(f.mapper.countStoreAuctionLink(auction,f.room),1);
        eq(lots.shopAuctions(f.room,null,false,1,query).get("total"),1);
        eq(f.db.count("SELECT COUNT(*) FROM live_lot WHERE auction_id=?",auction),0);
        long bid=f.db.insert("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no,status) VALUES(?,?,100,?,'won')",auction,f.buyer,UUID.randomUUID().toString());
        eq(f.mapper.recordStoreBidOrigin(bid,f.room),1);
        f.db.update("UPDATE auc_app_config SET config_value=JSON_SET(config_value,'$.auctionCommissionRate',5) WHERE config_key='business.fees'");
        long order=f.db.insert("INSERT INTO auc_order(order_no,user_id,merchant_id,auction_id,order_type,goods_amount,freight_amount,pay_amount,address_snapshot) VALUES(?,?,?,?,'auction',100,10,110,'{}')",UUID.randomUUID().toString(),f.buyer,store,auction);
        OrderSettlement.snapshot(f.mapper,map("orderId",order,"merchantId",store,"orderType","auction"));
        eq(f.mapper.shopOrderSplit(order).get("merchantId"),store);eq(f.mapper.shopOrderSplit(order).get("hostAmount"),"19.00");
        eq(f.mapper.shopOrderSplit(order).get("hostId"),f.host);
        shop.consign(goods,f.room,f.otherToken,false);
        eq(lots.goods(f.room,f.hostToken,1,query).get("total"),0);
        eq(f.mapper.countStoreAuctionLink(auction,f.room),0);
        eq(lots.shopAuctions(f.room,null,false,1,query).get("total"),0);
        eq(f.mapper.shopOrderSplit(order).get("hostAmount"),"19.00");
        long normal=LiveShopChecks.goods(f,store,"normal","approved");
        Map<String,Object> link=map("goodsId",normal,"enabled",true,"market",true);
        denied(()->shop.attach(f.room,f.hostToken,link));
        shop.consign(normal,f.room,f.otherToken,true);
        shop.attach(f.room,f.hostToken,link);shop.feature(f.room,f.hostToken,map("goodsId",normal));
        eq(shop.goods(f.room,null,false,1,Long.toString(normal)).get("total"),1);
        shop.consign(normal,f.room,f.otherToken,false);
        eq(shop.goods(f.room,null,false,1,Long.toString(normal)).get("total"),0);
    }

    private static void check(LiveFlowChecks f) {
        LiveShop shop=new LiveShop();shop.db=f.db;shop.live=f.live;shop.app=f.app;shop.orders=f.mapper;
        LiveCatalogue lots=new LiveCatalogue();lots.db=f.db;lots.live=f.live;lots.app=f.app;lots.orders=f.mapper;
        ShopFunds funds=new ShopFunds(f.db,f.tx);
        long store=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Distribution supplier','approved')",f.other);
        long official=PlatformShop.merchantId(f.mapper);
        long officialItem=LiveShopChecks.goods(f,official,"normal","approved");
        f.db.update("UPDATE auc_app_config SET config_value=JSON_SET(config_value,'$.mallCommissionRate',5,'$.auctionCommissionRate',5) WHERE config_key='business.fees'");
        funds.rate(store,30);
        Map<String,Object> item=map("title","Commission test","price","100","stock",5,"coverImage","/profile/test.jpg","sizeText","12 cm","weightGrams","125","artCategory","陶瓷","goodsType","normal","tradeTerms",map("returnPolicy","seven_days","shippingPolicy","free"),"distributionRate",20);
        long gid=id(f.app.saveSellerGoods(f.otherToken,null,item).get("goodsId"));
        eq(f.mapper.selectGoodsById(gid).get("distributionRate"),"20.00");
        item.remove("distributionRate");f.app.saveSellerGoods(f.otherToken,gid,item);
        eq(f.mapper.selectGoodsById(gid).get("distributionRate"),"20.00");
        item.put("distributionRate","110");denied(()->f.app.saveSellerGoods(f.otherToken,gid,item));
        item.put("distributionRate",null);f.app.saveSellerGoods(f.otherToken,gid,item);
        f.db.update("UPDATE auc_goods SET status='on_sale',audit_status='approved' WHERE goods_id=?",gid);
        String query=String.valueOf(gid);
        for(String viewer:Arrays.asList(null,f.buyerToken,f.hostToken)){
            Map<String,Object> detail=f.app.goodsDetail(gid,viewer);
            require(!detail.containsKey("distributionRate")&&!detail.containsKey("distributionQuote"),"Buyer received a commission");
        }
        denied(()->shop.myShowcases(f.hostToken));
        denied(()->shop.goods(f.room,f.hostToken,true,1,query,true));
        denied(()->shop.attach(f.room,f.hostToken,map("goodsId",gid,"market",true,"enabled",true)));
        long application=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Applying host','pending')",f.host);
        denied(()->shop.attach(f.room,f.hostToken,map("goodsId",gid,"market",true,"enabled",true)));
        f.db.update("UPDATE auc_merchant SET status='approved' WHERE merchant_id=?",application);
        require(shop.myShowcases(f.hostToken).stream().anyMatch(r->id(r.get("id"))==f.room),"Missing own showcase");
        Map<?,?> sellerQuote=(Map<?,?>)f.app.goodsDetail(gid,f.hostToken).get("distributionQuote");
        eq(sellerQuote.get("amount"),"28.50");
        require(!f.app.goodsDetail(gid,null).containsKey("distributionQuote"),"Seller quote cached for guest");
        eq(shop.goods(f.room,f.hostToken,true,1,query,false).get("total"),0);
        eq(first(shop.goods(f.room,f.hostToken,true,1,"Distribution supplier",true)).get("estimated_commission"),"28.50");
        eq(shop.goods(f.room,f.hostToken,true,1,String.valueOf(officialItem),true).get("total"),1);
        f.db.update("UPDATE auc_goods SET distribution_rate=0 WHERE goods_id=?",gid);
        eq(first(shop.goods(f.room,f.hostToken,true,1,query,true)).get("estimated_commission"),"0.00");
        f.db.update("UPDATE auc_goods SET distribution_rate=20 WHERE goods_id=?",gid);
        Map<?,?> quote=first(shop.goods(f.room,f.hostToken,true,1,query,true));
        eq(quote.get("host_rate"),"20.00");eq(quote.get("estimated_commission"),"19.00");
        Map<String,Object> link=map("goodsId",gid,"market",true,"enabled",true);
        denied(()->shop.attach(f.room,f.buyerToken,link));
        shop.attach(f.room,f.hostToken,link);shop.feature(f.room,f.hostToken,map("goodsId",gid));
        f.db.update("UPDATE live_room SET status='ended' WHERE id=?",f.room);
        require(!first(shop.goods(f.room,null,false,1,query)).containsKey("estimated_commission"),"Viewer received host quote");
        long address=f.db.insert("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,province,city,district,detail,is_default) VALUES(?,'Test','13800000000','北京','北京','朝阳','Test',1)",f.buyer);
        for(String roomStatus:List.of("preview","live","ended")){
            f.db.update("UPDATE live_room SET status=? WHERE id=?",roomStatus,f.room);
            eq(((Map<?,?>)f.live.view(f.room,null,false).get("shopItem")).get("goods_id"),gid);
        }
        String key=UUID.randomUUID().toString();
        Map<String,Object> body=map("addressId",address,"items",Arrays.asList(map("goodsId",gid,"quantity",1)),"quotedTotal","100.00",
                "acceptedGoodsTerms",Arrays.asList(map("goodsId",gid,"version",f.mapper.selectGoodsById(gid).get("version"))));
        long oid=id(shop.purchase(f.room,f.buyerToken,key,body).get(0).get("orderId"));
        f.db.update("UPDATE auc_goods SET distribution_rate=60 WHERE goods_id=?",gid);
        eq(shop.purchase(f.room,f.buyerToken,key,body).get(0).get("orderId"),oid);
        eq(f.mapper.shopOrderSplit(oid).get("hostAmount"),"19.00");
        f.app.createPayment(f.buyerToken,oid,map("channel","balance"));
        f.app.shipSellerOrder(f.otherToken,oid,map("carrierCode","shunfeng","carrierName","顺丰速运","trackingNo","SF123456789012"));
        f.app.confirmReceipt(f.buyerToken,oid);
        eq(funds.account(store).get("available"),"76.00");
        eq(f.db.one("SELECT available FROM live_income_account WHERE user_id=?",f.host).get("available"),"19.00");
        f.db.update("UPDATE auc_goods SET storefront_hidden=1 WHERE goods_id=?",gid);
        eq(shop.goods(f.room,null,false,1,query).get("total"),0);
        denied(()->shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),body));
        long ag=LiveShopChecks.goods(f,store,"auction","approved");
        f.db.update("UPDATE auc_goods SET distribution_rate=40 WHERE goods_id=?",ag);
        long aid=f.db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status) VALUES(?,100,100,1,5,NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),'running')",ag);
        String auctionQuery=String.valueOf(ag);
        f.db.update("UPDATE auc_auction SET status='preview' WHERE auction_id=?",aid);
        eq(lots.shopAuctions(f.room,f.hostToken,true,1,auctionQuery,false).get("total"),0);
        lots.storeAuctionLink(f.room,aid,f.hostToken,true,true);
        for(String roomStatus:List.of("preview","live","ended")){
            f.db.update("UPDATE live_room SET status=? WHERE id=?",roomStatus,f.room);
            Map<String,Object> state=f.live.view(f.room,null,false);
            Map<?,?> card=(Map<?,?>)((List<?>)state.get("storeAuctionLinks")).get(0);
            eq(card.get("auction_id"),aid);eq(card.get("status"),"preview");
            eq(state.get("shopItem"),null);
        }
        f.db.update("UPDATE auc_auction SET status='running' WHERE auction_id=?",aid);

        eq(first(lots.shopAuctions(f.room,f.hostToken,true,1,auctionQuery)).get("estimated_commission"),"38.00");
        lots.storeAuctionLink(f.room,aid,f.hostToken,true,true);
        eq(lots.shopAuctions(f.room,null,false,1,auctionQuery).get("total"),1);
        eq(f.db.count("SELECT COUNT(*) FROM live_lot WHERE auction_id=?",aid),0);
        eq(LiveShop.count(f.db,f.live.room(f.room,false)),1);
        f.db.update("UPDATE auc_auction SET rule_snapshot=JSON_OBJECT('base','start_price','baseAmount',100,'ratio',5,'depositAmount',5,'paymentHours',48,'penaltyPercent',100) WHERE auction_id=?",aid);
        Map<String,Object> confirmation=map("accepted",true,"addressId",address,"freightAmount",0,"sourceRoomId",f.room);
        long depositOrder=id(f.app.payDeposit(f.buyerToken,aid,confirmation).get("orderId"));
        Map<String,Object> depositPage=f.app.pageData("pages/product/order_detail",depositOrder,null,null,null,null,null,null,false,null,f.buyerToken);
        eq(((Map<?,?>)depositPage.get("liveContext")).get("source_room_id"),f.room);
        long bid=f.db.insert("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no,status) VALUES(?,?,125,?,'won')",aid,f.buyer,UUID.randomUUID().toString());
        eq(f.mapper.recordStoreBidOrigin(bid,f.room),1);
        long won=f.db.insert("INSERT INTO auc_order(order_no,user_id,merchant_id,auction_id,order_type,goods_amount,freight_amount,pay_amount,address_snapshot) VALUES(?,?,?,?,'auction',125,10,135,'{}')",UUID.randomUUID().toString(),f.buyer,store,aid);
        OrderSettlement.snapshot(f.mapper,map("orderId",won,"merchantId",store,"orderType","auction"));
        eq(f.mapper.shopOrderSplit(won).get("hostAmount"),"47.50");eq(f.mapper.shopOrderSplit(won).get("hostId"),f.host);
        lots.storeAuctionLink(f.room,aid,f.hostToken,false,true);
        eq(lots.shopAuctions(f.room,null,false,1,auctionQuery).get("total"),0);
    }
}
