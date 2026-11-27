package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Local SQL integration: reservations, permission boundaries, histories and archive snapshots. */
public class LiveCatalogueChecks {
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Only isolated local test DB");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
        f.tx.execute(tx->{try{checks(f);return null;}finally{tx.setRollbackOnly();}});
        System.out.println("PASS: scheduled lots, member-only reminders, idempotent events, ownership checks, paged bids and personal auctions, paid-only rankings, L6 ranking pin and ranking switch, lot-page reminders, per-lot payment window, animation snapshot, archive/restore, adult confirmation for gifts");
    }
    @SuppressWarnings("unchecked") static List<Map<String,Object>> rows(Map<String,Object> result){return (List<Map<String,Object>>)result.get("rows");}
    static void checks(LiveFlowChecks f) {
        LiveCatalogue c=new LiveCatalogue();c.db=f.db;c.live=f.live;c.auctions=f.auctions;c.app=f.app;c.orders=f.mapper;
        f.room=id(f.live.saveRoom(null,map("title","计划验收","title_en","Schedule acceptance","mode","auction","host_user_id",f.host),"test").get("id"));
        long rid=f.room,aid=f.lot();
        denied(()->c.reserve(rid,aid,f.buyerToken,true)); // draft cannot be exposed through an auxiliary endpoint
        eq(c.lotReminder(aid,f.buyerToken).get("live"),false);
        denied(()->c.schedule(rid,f.buyerToken,false,"",map("plannedAt",f.db.now()+600000)));
        denied(()->c.schedule(rid,f.hostToken,false,"",map("plannedAt",f.db.now()-1000)));
        c.schedule(rid,f.hostToken,false,"",map("plannedAt",f.db.now()+600000));
        f.live.control(rid,f.hostToken,false,"",map("action","preview"));
        Map<String,Object> reminder=c.lotReminder(aid,f.buyerToken);eq(reminder.get("live"),true);eq(reminder.get("roomId"),rid);eq(reminder.get("reserved"),false);
        c.reserve(rid,aid,f.buyerToken,true);c.reserve(rid,aid,f.buyerToken,true);
        eq(c.lotReminder(aid,f.buyerToken).get("reserved"),true);eq(c.lotReminder(aid,null).get("reserved"),false);
        eq(f.db.count("SELECT COUNT(*) FROM live_reservation WHERE auction_id=?",aid),1);
        eq(rows(c.mine(f.buyerToken,"reserved",1)).size(),1);eq(rows(c.mine(f.otherToken,"all",1)).size(),0);
        long scheduled=f.db.now()+180000;
        Map<String,Object> detail=map("plannedAt",scheduled,"title_en","Test artwork","description_en","Full description","duration_seconds",37);
        c.detail(rid,aid,f.hostToken,false,"",detail);c.detail(rid,aid,f.hostToken,false,"",detail);
        eq(c.notices(f.buyerToken,1).get("total"),1);eq(c.notices(f.otherToken,1).get("total"),0);
        c.remind();c.remind();eq(c.notices(f.buyerToken,1).get("total"),2);
        long nid=id(rows(c.notices(f.buyerToken,1)).get(0).get("id"));c.readNotice(f.otherToken,nid);eq(c.notices(f.buyerToken,1).get("unread"),2);
        c.readNotice(f.buyerToken,nid);eq(c.notices(f.buyerToken,1).get("unread"),1);
        c.reserve(rid,aid,f.buyerToken,false);c.detail(rid,aid,f.hostToken,false,"",map("plannedAt",scheduled+3000,"duration_seconds",37));eq(c.notices(f.buyerToken,1).get("total"),2);
        c.reserve(rid,aid,f.buyerToken,true);
        f.live.control(rid,f.hostToken,false,"",map("action","start"));f.auctions.control(rid,aid,f.hostToken,false,"",map("action","start"));
        long duration=f.db.count("SELECT TIMESTAMPDIFF(SECOND,start_time,end_time) FROM auc_auction WHERE auction_id=?",aid);eq(duration,37);
        eq(c.notices(f.buyerToken,1).get("total"),3);denied(()->c.reserve(rid,aid,f.otherToken,true));
        for(int n=0;n<145;n++)f.db.update("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no,status) VALUES(?,?,?,?, 'outbid')",aid,f.buyer,110+n,"TEST"+UUID.randomUUID().toString().replace("-", ""));
        eq(c.bids(rid,aid,null,8).get("total"),145);eq(rows(c.bids(rid,aid,null,8)).size(),5);
        require(!rows(c.bids(rid,aid,null,1)).get(0).containsKey("user_id"),"Public bids leaked member id");
        denied(()->c.bids(rid,aid+100000,null,1));denied(()->c.mine(f.buyerToken,"unknown",1));denied(()->c.bids(rid,aid,null,0));
        eq(c.mine(f.buyerToken,"ongoing",1).get("total"),1);
        f.db.update("UPDATE auc_auction SET status='success',winner_user_id=? WHERE auction_id=?",f.buyer,aid);
        eq(c.mine(f.buyerToken,"won",1).get("total"),1);eq(c.mine(f.otherToken,"won",1).get("total"),0);
        f.db.update("UPDATE auc_auction SET status='failed' WHERE auction_id=?",aid);eq(c.mine(f.buyerToken,"unsold",1).get("total"),1);
        // Merchant ownership must be checked before calling the shared admin attach operation.
        long aid2=f.lot();f.db.update("DELETE FROM live_lot WHERE auction_id=?",aid2);eq(c.lotReminder(aid2,f.buyerToken).get("live"),false);
        denied(()->c.attach(rid,f.buyerToken,map("auctionId",aid2,"depositAmount",10,"bidIncrement",1)));
        denied(()->c.attach(rid,f.hostToken,map("auctionId",aid2,"depositAmount",10,"bidIncrement",1)));
        long merchant=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'本地测试店','approved')",f.host);
        f.db.update("UPDATE auc_goods g JOIN auc_auction a ON a.goods_id=g.goods_id SET g.merchant_id=? WHERE a.auction_id=?",merchant,aid2);
        eq(c.candidates(rid,f.hostToken,1).get("total"),1);
        Map<String,Object> available=rows(c.goods(rid,f.hostToken,1,"")).get(0);
        eq(available.get("availability"),"attach");
        denied(()->c.goods(rid,f.buyerToken,1,""));
        denied(()->c.goods(rid,f.hostToken,0,""));
        f.db.update("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no,status) VALUES(?,?,?,?, 'outbid')",aid2,f.buyer,100,"TEST"+UUID.randomUUID().toString().replace("-",""));
        eq(rows(c.goods(rid,f.hostToken,1,"")).get(0).get("availability"),"auction_locked");
        eq(c.candidates(rid,f.hostToken,1).get("total"),0);
        denied(()->c.attach(rid,f.hostToken,map("auctionId",aid2,"depositAmount",10,"bidIncrement",1)));
        f.db.update("DELETE FROM auc_bid WHERE auction_id=?",aid2);
        // The balance window defaults to 48 hours and can be set per lot within the platform range.
        denied(()->c.attach(rid,f.hostToken,map("auctionId",aid2,"depositAmount",10,"bidIncrement",1,"paymentHours",0)));
        c.attach(rid,f.hostToken,map("auctionId",aid2,"depositAmount",10,"bidIncrement",1,"paymentHours",72));eq(c.candidates(rid,f.hostToken,1).get("total"),0);
        eq(com.ruoyi.auction.service.TradeTerms.read(f.db.one("SELECT rule_snapshot FROM auc_auction WHERE auction_id=?",aid2).get("rule_snapshot")).get("paymentHours"),72);
        f.db.update("UPDATE auc_app_config SET config_value=? WHERE config_key='auction.trade_rules'","{\"enabled\":true,\"base\":\"start_price\",\"refundAt\":\"offset\",\"paymentHours\":48,\"penaltyPercent\":100}");
        long newGoods=f.db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status,trade_terms) VALUES(?,'本店新建拍品','',100,1,'auction','on_sale','approved',?)",merchant,"{\"returnPolicy\":\"seven_days\",\"shippingPolicy\":\"free\",\"fee\":\"0\",\"remoteProvinces\":[]}");
        eq(rows(c.goods(rid,f.hostToken,1,String.valueOf(newGoods))).get(0).get("availability"),"create");
        // Pending uploads remain visible with a reason; new inventory is not capped at the old 100-option list.
        long newest=0;
        for(int n=0;n<23;n++) newest=f.db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status) VALUES(?,?,'/profile/local-test.jpg',100,1,'auction','draft','pending')",merchant,"直播筛选回归 "+n);
        Map<String,Object> found=c.goods(rid,f.hostToken,1,"直播筛选回归");eq(found.get("total"),23);eq(rows(found).size(),20);
        eq(rows(found).get(0).get("goods_id"),newest);eq(rows(found).get(0).get("availability"),"review_pending");
        eq(rows(c.goods(rid,f.hostToken,2,"直播筛选回归")).size(),3);
        eq(c.goods(rid,f.hostToken,1,"不存在的作品标题").get("total"),0);
        f.db.update("UPDATE auc_goods SET merchant_id=? WHERE goods_id=?",com.ruoyi.auction.service.PlatformShop.merchantId(f.mapper),newest);
        eq(c.goods(rid,f.hostToken,1,String.valueOf(newest)).get("total"),0);
        java.time.LocalDateTime start=java.time.LocalDateTime.now().plusDays(1);
        java.time.format.DateTimeFormatter date=java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        Map<String,Object> newLot=map("goodsId",newGoods,"startPrice",100,"depositRatio",10,"bidIncrement",10,"startTime",start.format(date),"endTime",start.plusHours(1).format(date));
        long creationTime=start.atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()/1000*1000;
        newLot.put("liveStartAt",creationTime);newLot.put("liveEndAt",creationTime+90000);newLot.put("durationSeconds",90);
        denied(()->c.createLot(rid,f.buyerToken,newLot));
        long created=id(c.createLot(rid,f.hostToken,newLot).get("auctionId"));
        eq(f.db.count("SELECT COUNT(*) FROM live_lot WHERE room_id=? AND auction_id=?",rid,created),1);
        eq(rows(c.goods(rid,f.hostToken,1,String.valueOf(newGoods))).get(0).get("availability"),"linked");
        eq(f.db.count("SELECT duration_seconds FROM live_lot_detail WHERE auction_id=?",created),90);
        eq(f.db.count("SELECT UNIX_TIMESTAMP(planned_at)*1000 FROM live_lot_detail WHERE auction_id=?",created),creationTime);
        denied(()->c.createLot(rid,f.hostToken,newLot));
        for(String kind:new String[]{"paid","gift"})f.db.update("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds,points) VALUES(?,?,?,?,'completed',60,10)",rid,"paid".equals(kind)?f.buyer:f.other,kind,UUID.randomUUID().toString());
        eq(c.ranking(rid,null,"all",1).get("total"),2);eq(c.ranking(rid,null,"paid",1).get("total"),1);
        // An L6 gift pins its sender above higher point totals; switching the ranking off hides it from viewers only.
        f.db.update("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds,points,priority) VALUES(?,?,'gift',?,'completed',0,1,6)",rid,f.other,UUID.randomUUID().toString());
        f.db.update("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds,points) VALUES(?,?,'paid',?,'completed',60,100)",rid,f.buyer,UUID.randomUUID().toString());
        Map<String,Object> top=rows(c.ranking(rid,null,"all",1)).get(0);eq(top.get("pinned"),1);eq(new java.math.BigDecimal(top.get("points").toString()).compareTo(new java.math.BigDecimal("11")),0);
        eq(new java.math.BigDecimal(rows(c.ranking(rid,null,"paid",1)).get(0).get("points").toString()).compareTo(new java.math.BigDecimal("110")),0);
        eq(((List<?>)f.live.view(rid,null,false).get("ranking")).size(),2);
        f.live.saveSettings(map("free_enabled",true,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true,"ranking_enabled",false),"test");
        denied(()->c.ranking(rid,null,"all",1));eq(c.adminRanking(rid,"all",1).get("total"),2);
        Map<String,Object> hidden=f.live.view(rid,null,false);eq(hidden.get("rankingEnabled"),false);eq(((List<?>)hidden.get("ranking")).size(),0);
        f.live.saveSettings(map("free_enabled",true,"paid_enabled",true,"gifts_enabled",true,"cohost_enabled",true,"ranking_enabled",true),"test");eq(c.ranking(rid,null,"all",1).get("total"),2);
        Map<String,Object> product=map("kind","gift","name","动画","name_en","Animation","price",1,"enabled",true,"animation_url","/profile/crown.webm","effect","pinned");
        long pid=id(f.live.saveProduct(null,product,"test").get("id"));f.live.removeProduct(pid,"test");
        require(f.live.products().stream().noneMatch(p->id(p.get("id"))==pid),"Archive remained visible");
        require(f.live.products(true).stream().anyMatch(p->id(p.get("id"))==pid),"Archive disappeared");
        denied(()->f.live.apply(rid,f.buyerToken,map("kind","gift","productId",pid,"price",1,"requestKey",UUID.randomUUID().toString(),"termsVersion",TERMS_VERSION,"accepted",true)));
        f.live.restoreProduct(pid,"test");f.live.saveProduct(pid,product,"test");
        f.live.control(rid,f.hostToken,false,"",map("action","settings","gifts_enabled",true));
        f.live.verify(f.buyer,map("status","approved","reference","local-test","adult",true),"test");
        Map<String,Object> entry=f.live.apply(rid,f.buyerToken,map("kind","gift","productId",pid,"price",1,"requestKey",UUID.randomUUID().toString(),"termsVersion",TERMS_VERSION,"accepted",true));
        require(entry.get("product_snapshot").toString().contains("crown.webm"),"Animation missing from order snapshot");
        f.live.removeProduct(pid,"test");eq(f.entry(id(entry.get("id"))).get("status"),"pending_payment");
        f.db.update("DELETE FROM live_verification WHERE user_id=?",f.buyer);f.db.update("DELETE FROM live_age_check WHERE user_id=?",f.buyer);
        agreementsAndIdentity(f);
        checkStoreAuctionSync(f,c,merchant);
    }
    static void agreementsAndIdentity(LiveFlowChecks f){
        LiveAgreements terms=new LiveAgreements();terms.db=f.db;
        for(String kind:new String[]{"auction","appraisal","privacy"}){
            long doc=id(terms.draft(map("kind",kind,"title","本地核对协议","title_en","Local test terms","content","本地测试文本，不用于正式运营。","content_en","Local test text. Not for production."),"test").get("id"));terms.publish(doc,"test");denied(()->terms.publish(doc,"test"));
        }
        String v=terms.bundle().get("version").toString();eq(terms.bundle().get("ready"),true);
        denied(()->terms.accept(f.buyer,"appraisal","stale",true));denied(()->terms.accept(f.buyer,"appraisal",v,false));
        terms.accept(f.buyer,"appraisal",v,true);terms.accept(f.buyer,"appraisal",v,true);
        eq(f.db.count("SELECT COUNT(*) FROM live_agreement_acceptance WHERE user_id=? AND context='appraisal'",f.buyer),2);
        long updated=id(terms.draft(map("kind","privacy","title","新隐私版本","title_en","New privacy version","content","新测试文本","content_en","New test text"),"test").get("id"));terms.publish(updated,"test");denied(()->terms.accept(f.buyer,"appraisal",v,true));
        LiveIdentity identity=new LiveIdentity();identity.db=f.db;identity.live=f.live;identity.agreements=terms;identity.encryptionKey=Base64.getEncoder().encodeToString(new byte[32]);
        byte[] image=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l9sAAAAASUVORK5CYII=");
        Map<String,Object>b=map("name","本地核对用户","country","中国","documentType","identity","phone","13800000000","idNumber","11010519491231002x","accepted",true,"termsVersion",terms.bundle().get("version"));
        for(String valid:new String[]{"11010519491231002X","11010519491231002x"})eq(LiveIdentity.validIdentityNumber(valid),true);
        for(String invalid:new String[]{"110105194912310020","11010519491231002","11010519491231002X0"})eq(LiveIdentity.validIdentityNumber(invalid),false);
        denied(()->identity.submit(f.buyerToken,b,"invalid-image".getBytes(java.nio.charset.StandardCharsets.UTF_8),image));
        denied(()->identity.submit(f.buyerToken,b,image,null));
        denied(()->identity.submit(f.buyerToken,b,image,new byte[]{1}));
        long req=identity.submit(f.buyerToken,b,image,image);denied(()->identity.submit(f.buyerToken,b,image,image));
        eq(rows(identity.mine(f.buyerToken)).get(0).get("status"),"pending");eq(rows(identity.mine(f.otherToken)).size(),0);
        Map<String,Object> raw=f.db.one("SELECT personal_data,evidence FROM live_identity_application WHERE id=?",req);
        require(!Arrays.equals((byte[])raw.get("evidence"),image),"Identity material stored unencrypted");
        eq(identity.read(req,"test-admin","detail").get("name"),"本地核对用户");require(Arrays.equals((byte[])identity.read(req,"test-admin","front").get("bytes"),image),"Evidence failed to decrypt");
        eq(identity.read(req,"test-admin","detail").get("idNumber"),"11010519491231002X");
        eq(identity.read(req,"test-admin","detail").get("hasBack"),true);
        eq(identity.read(req,"test-admin","detail").get("phone"),"13800000000");
        require(Arrays.equals((byte[])identity.read(req,"test-admin","back").get("bytes"),image),"Back image failed to decrypt");
        denied(()->identity.review(req,map("status","rejected","reference","test","reason",""),"test"));
        identity.review(req,map("status","rejected","reference","test","reason","请补充清晰图片"),"test");eq(rows(identity.mine(f.buyerToken)).get(0).get("reason"),"请补充清晰图片");
        long retry=identity.submit(f.buyerToken,b,image,image);identity.review(retry,map("status","approved","reference","test-approved"),"test");eq(identity.mine(f.buyerToken).get("verified"),true);eq(identity.mine(f.buyerToken).get("adult"),false);
        // Without a confirmed age the member may submit again for gifts; turning that down keeps the bidding approval.
        f.db.update("UPDATE live_identity_application SET created_at=DATE_SUB(created_at,INTERVAL 2 DAY) WHERE user_id=?",f.buyer);
        long age=identity.submit(f.buyerToken,b,image,image);identity.review(age,map("status","rejected","reference","test-age","reason","出生日期不清晰"),"test");
        eq(identity.mine(f.buyerToken).get("verified"),true);eq(identity.mine(f.buyerToken).get("adult"),false);
        long adult=identity.submit(f.buyerToken,b,image,image);identity.review(adult,map("status","approved","reference","test-adult","adult",true),"test");
        eq(identity.mine(f.buyerToken).get("adult"),true);denied(()->identity.submit(f.buyerToken,b,image,image));
        long legacy=f.db.insert("INSERT INTO live_identity_application(user_id,personal_data,evidence,evidence_type,status) VALUES(?,?,?,?,?)",f.other,identity.encrypt("{\"name\":\"legacy\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),f.other+":personal"),identity.encrypt(image,f.other+":evidence"),"image/png","approved");
        eq(identity.read(legacy,"test-admin","detail").get("hasBack"),false);eq(identity.read(legacy,"test-admin","detail").get("name"),"legacy");
        require(Arrays.equals((byte[])identity.read(legacy,"test-admin","front").get("bytes"),image),"Legacy evidence failed to decrypt");
        denied(()->identity.read(legacy,"test-admin","back"));
        // A rejected identity never keeps an adult confirmation.
        f.live.verify(f.buyer,map("status","rejected","reference","test-revoke","adult",true),"test");eq(identity.mine(f.buyerToken).get("adult"),false);
    }

    private static void checkStoreAuctionSync(LiveFlowChecks f,LiveCatalogue catalogue,long merchant) {
        long goods=LiveShopChecks.goods(f,merchant,"auction","approved");
        long auction=f.db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status,rule_snapshot)"+
                " VALUES(?,100,100,10,10,DATE_SUB(NOW(),INTERVAL 1 MINUTE),DATE_ADD(NOW(),INTERVAL 1 HOUR),'running','{}')",goods);
        long first=f.db.insert("INSERT INTO live_room(host_user_id,title,mode,status) VALUES(?,'挂载拍品甲','auction','live')",f.host);
        long second=f.db.insert("INSERT INTO live_room(host_user_id,title,mode,status) VALUES(?,'挂载拍品乙','auction','live')",f.host);
        for(long room:new long[]{first,second})
            catalogue.storeAuctionLink(room,auction,f.hostToken,true);
        eq(catalogue.lotReminder(auction,null).get("roomId"),second);
        eq(catalogue.lotReminder(auction,null,first).get("roomId"),first);
        eq(catalogue.lotReminder(auction,null,first).get("storeLinked"),true);
        for(long member:new long[]{f.buyer,f.other})
            f.db.update("INSERT INTO auc_deposit(auction_id,user_id,amount,status) VALUES(?,?,10,'frozen')",auction,member);
        // A storefront bid must reach every public room displaying the same auction.
        f.app.bid(f.buyerToken,auction,map("amount",110));
        for(long room:new long[]{first,second}) {
            Map<?,?> lot=(Map<?,?>)f.live.view(room,null,false).get("auction");
            eq(lot.get("auctionId"),auction);eq(lot.get("currentPrice"),"110.00");
            eq(lot.get("storeLinked"),true);eq(lot.get("nativeLive"),false);
            eq(rows(catalogue.bids(room,auction,null,1)).get(0).get("amount"),"110.00");
            eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='bid'",room),1);
        }
        // A bid made in one room must update the storefront and the second room once.
        f.app.bid(f.otherToken,auction,map("amount",120,"sourceRoomId",first));
        Map<String,Object> shop=f.app.auction(auction);
        eq(shop.get("price"),"120.00");eq(shop.get("bidCount"),2);
        eq(rows(catalogue.bids(second,auction,null,1)).get(0).get("amount"),"120.00");
        eq(((Map<?,?>)f.live.view(first,null,false,auction).get("auction")).get("currentPrice"),"120.00");
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id IN (?,?) AND kind='bid'",first,second),4);
        eq(f.db.count("SELECT COUNT(*) FROM auc_shop_bid_origin o JOIN auc_bid b ON b.bid_id=o.bid_id WHERE o.room_id=? AND b.auction_id=?",first,auction),1);
        catalogue.storeAuctionLink(first,auction,f.hostToken,false);
        eq(f.live.view(first,null,false,auction).get("auction"),null);
        eq(catalogue.lotReminder(auction,null,first).get("roomId"),second);
        denied(()->catalogue.bids(first,auction,null,1));
        f.db.update("UPDATE auc_auction SET status='success' WHERE auction_id=?",auction);
        f.db.update("UPDATE auc_goods SET stock=0 WHERE goods_id=?",goods);
        Map<?,?> result=(Map<?,?>)f.live.view(second,null,false,auction).get("auction");
        eq(result.get("currentPrice"),"120.00");
        eq(rows(catalogue.bids(second,auction,null,1)).size(),2);
        eq(f.live.view(first,null,false,auction).get("auction"),null);
    }
}
