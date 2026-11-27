package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Isolated database checkout checks. All inventory and payments below are synthetic. */
public class LiveShopChecks {
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))throw new IllegalArgumentException("Local test database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
        LiveShop shop=new LiveShop();shop.db=f.db;shop.live=f.live;shop.app=f.app;shop.orders=f.mapper;
        f.tx.execute(status->{try{
            f.room=id(f.live.saveRoom(null,map("title","测试店铺","title_en","Test shop","host_user_id",f.host,"mode","shop"),"test").get("id"));
            f.live.control(f.room,null,true,"test",map("action","start"));
            long merchant=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Local shop','approved')",f.host);
            long stranger=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Other shop','approved')",f.other);
            long goods=goods(f,merchant,"normal","approved"),foreign=goods(f,stranger,"normal","approved"),auction=goods(f,merchant,"auction","approved"),pending=goods(f,merchant,"normal","pending");
            denied(()->shop.goods(f.room,f.buyerToken,true,1,""));
            denied(()->shop.attach(f.room,f.buyerToken,map("goodsId",goods,"enabled",true)));
            for(long invalid:Arrays.asList(foreign,auction,pending))denied(()->shop.attach(f.room,f.hostToken,map("goodsId",invalid,"enabled",true)));
            shop.attach(f.room,f.hostToken,map("goodsId",goods,"enabled",true));
            eq(shop.goods(f.room,null,false,1,"").get("total"),1);eq(LiveShop.preview(f.db,f.live.room(f.room,false)).get("goods_id"),goods);
            long next=goods(f,merchant,"normal","approved");
            denied(()->shop.feature(f.room,f.hostToken,map("goodsId",next)));
            shop.attach(f.room,f.hostToken,map("goodsId",next,"enabled",true));
            denied(()->shop.feature(f.room,f.buyerToken,map("goodsId",goods)));
            denied(()->shop.feature(f.room,f.hostToken,map("goodsId",foreign)));
            shop.feature(f.room,f.hostToken,map("goodsId",goods));
            eq(LiveShop.preview(f.db,f.live.room(f.room,false)).get("goods_id"),goods);
            shop.feature(f.room,f.hostToken,map("goodsId",next));
            eq(LiveShop.preview(f.db,f.live.room(f.room,false)).get("goods_id"),next);
            Map<String,Object> chosen=((List<Map<String,Object>>)shop.goods(f.room,null,false,1,"").get("rows")).stream().filter(v->id(v.get("goods_id"))==next).findFirst().get();
            require(yes(chosen.get("featured")),"Viewer list must show selected product");
            f.db.update("UPDATE auc_goods SET stock=0 WHERE goods_id=?",next);
            eq(LiveShop.preview(f.db,f.live.room(f.room,false)).get("goods_id"),goods);
            denied(()->shop.feature(f.room,f.hostToken,map("goodsId",next)));
            shop.attach(f.room,f.hostToken,map("goodsId",next,"enabled",false));
            eq(f.db.count("SELECT COUNT(*) FROM live_shop_featured WHERE room_id=?",f.room),0);
            long address=f.db.insert("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,province,city,district,detail,is_default) VALUES(?,'Local test','13800000000','北京市','北京市','朝阳区','测试，不发货',1)",f.buyer);
            String key=UUID.randomUUID().toString();Map<String,Object> body=map("addressId",address,"items",Arrays.asList(map("goodsId",goods,"quantity",1)),"quotedTotal","10.00");
            denied(()->shop.purchase(f.room,null,key,body));
            denied(()->shop.purchase(f.room,f.otherToken,key,body));
            Map<String,Object> mixed=new HashMap<>(body);mixed.put("items",Arrays.asList(map("goodsId",goods,"quantity",1),map("goodsId",foreign,"quantity",1)));
            denied(()->shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),mixed));
            List<Map<String,Object>> bought=shop.purchase(f.room,f.buyerToken,key,body);long oid=id(bought.get(0).get("orderId"));
            eq(f.db.one("SELECT stock FROM auc_goods WHERE goods_id=?",goods).get("stock"),0);
            eq(shop.goods(f.room,null,false,1,"").get("total"),0);eq(shop.goods(f.room,f.hostToken,false,1,"").get("total"),1);
            eq(shop.purchase(f.room,f.buyerToken,key,body).get(0).get("orderId"),oid);
            denied(()->shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),body));
            Map<String,Object> page=f.app.pageData("pages/product/order_detail",oid,null,null,null,null,null,null,false,null,f.buyerToken);
            eq(((Map<?,?>)page.get("liveContext")).get("room_id"),f.room);
            denied(()->f.app.pageData("pages/product/order_detail",oid,null,null,null,null,null,null,false,null,f.otherToken));
            f.app.createPayment(f.buyerToken,oid,map("channel","balance"));
            eq(f.db.one("SELECT status,pay_amount FROM auc_order WHERE order_id=?",oid).get("status"),"pending_shipment");
            eq(f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.buyer).get("balance"),"9990.00");
            shop.attach(f.room,f.hostToken,map("goodsId",goods,"enabled",false));eq(shop.goods(f.room,f.hostToken,false,1,"").get("total"),0);

            long multi=goods(f,merchant,"normal","approved");
            f.db.update("UPDATE auc_goods SET has_skus=1,stock=3 WHERE goods_id=?",multi);
            long small=f.db.insert("INSERT INTO auc_goods_sku(goods_id,spec_text,size_text,price,stock) VALUES(?,'小号','10cm',12,1)",multi);
            long large=f.db.insert("INSERT INTO auc_goods_sku(goods_id,spec_text,size_text,price,stock) VALUES(?,'大号','20cm',20,2)",multi);
            shop.attach(f.room,f.hostToken,map("goodsId",multi,"enabled",true));
            Map<String,Object> variants=map("addressId",address,"items",Arrays.asList(map("goodsId",multi,"skuId",small,"quantity",1),map("goodsId",multi,"skuId",large,"quantity",2)),"quotedTotal","52.00","acceptedGoodsTerms",Arrays.asList(map("goodsId",multi,"version",0)));
            Map<String,Object> stale=new HashMap<>(variants);stale.put("quotedTotal","0.01");denied(()->shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),stale));
            stale.put("quotedTotal","52.00");stale.put("acceptedGoodsTerms",Collections.emptyList());denied(()->shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),stale));
            long variantOrder=id(shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),variants).get(0).get("orderId"));
            eq(f.db.one("SELECT pay_amount FROM auc_order WHERE order_id=?",variantOrder).get("pay_amount"),"52.00");
            eq(f.db.count("SELECT COUNT(*) FROM auc_order_item WHERE order_id=?",variantOrder),2);
            eq(f.db.one("SELECT stock FROM auc_goods_sku WHERE sku_id=?",large).get("stock"),0);
            denied(()->f.live.control(f.room,f.buyerToken,false,"test",map("action","switch","mode","auction")));
            f.live.control(f.room,f.hostToken,false,"test",map("action","switch","mode","auction"));
            denied(()->shop.purchase(f.room,f.buyerToken,UUID.randomUUID().toString(),variants));
            eq(shop.purchase(f.room,f.buyerToken,key,body).get(0).get("orderId"),oid);
            System.out.println("PASS: Live shop host ownership, eligible inventory, sold-out management, auth/address isolation, single-product checkout, price/SKU confirmation, stock reservation, retry idempotency, order room binding, balance payment and sold-out guard after mode changes");
        }finally{status.setRollbackOnly();}return null;});
    }
    static long goods(LiveFlowChecks f,long merchant,String type,String audit){return f.db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status) VALUES(?,'Local test product','/profile/test.jpg',10,1,?,'on_sale',?)",merchant,type,audit);}
}
