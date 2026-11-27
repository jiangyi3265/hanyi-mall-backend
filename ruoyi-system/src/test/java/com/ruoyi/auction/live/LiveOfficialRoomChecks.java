package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
/** Uses only the isolated local database; all created rooms, orders and inventory roll back. */
public class LiveOfficialRoomChecks {
 public static void main(String[] args)throws Exception{
  if(args.length!=1||!args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))throw new IllegalArgumentException("Local test DB only");
  ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
  LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
  f.tx.execute(tx->{try{check(f);return null;}finally{tx.setRollbackOnly();}});
  System.out.println("PASS: official room binding, public visibility, fixed platform identity, host and inventory isolation, auction creation/attachment, shop purchase, host reassignment, immutable store binding");
 }
 static void check(LiveFlowChecks f){
  LiveCatalogue c=new LiveCatalogue();c.db=f.db;c.live=f.live;c.auctions=f.auctions;c.app=f.app;c.orders=f.mapper;
  LiveShop s=new LiveShop();s.db=f.db;s.live=f.live;s.app=f.app;s.orders=f.mapper;
  long platform=com.ruoyi.auction.service.PlatformShop.merchantId(f.mapper);
  long own=f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Host personal shop','approved')",f.host);
  long official=LiveShopChecks.goods(f,platform,"auction","approved"),personal=LiveShopChecks.goods(f,own,"auction","approved");
  f.db.update("UPDATE auc_goods SET trade_terms=? WHERE goods_id IN (?,?)","{\"returnPolicy\":\"seven_days\",\"shippingPolicy\":\"free\"}",official,personal);
  Map<String,Object> body=map("title","官方测试","title_en","Official test","host_user_id",f.host,"officialShop",true,"merchantId",own);
  denied(()->f.live.saveRoom(null,body,"test"));
  // Site-wide identity flow works even while live.enabled=false, while preserving auth, agreements, file safety, adult gate, and live feature gates.
  LiveAgreements terms=new LiveAgreements();terms.db=f.db;
  for(String kind:new String[]{"auction","appraisal","privacy"}){
   long doc=id(terms.draft(map("kind",kind,"title","实名入口测试协议","title_en","Test terms","content","本地测试文本","content_en","Local test"),"test").get("id"));
   terms.publish(doc,"test");
  }
  LiveIdentity identity=new LiveIdentity();identity.db=f.db;identity.live=f.live;identity.agreements=terms;
  identity.encryptionKey=Base64.getEncoder().encodeToString(new byte[32]);
  byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l9sAAAAASUVORK5CYII=");
  Map<String,Object> appBody=map("name","受邀专家测试","country","中国","documentType","identity","phone","13800000000","idNumber","11010519491231002x","accepted",true,"termsVersion",terms.bundle().get("version"));
  try {
   set(f.live,"enabled",false);
   // Live features remain gated when live.enabled=false.
   denied(()->f.live.saveRoom(null,body,"test"));
   denied(()->f.live.settings());
   denied(()->f.live.room(f.room,false));
   // Site-wide identity still enforces authentication, valid agreements, and safe image files while live is closed.
   denied(()->identity.mine("invalid-token"));
   eq(terms.bundle().get("ready"),true);
   denied(()->identity.submit(f.hostToken,map("name","受邀专家测试","country","中国","documentType","identity","phone","13800000000","idNumber","11010519491231002x","accepted",true,"termsVersion","stale"),png,png));
   denied(()->identity.submit(f.hostToken,appBody,"not-an-image".getBytes(java.nio.charset.StandardCharsets.UTF_8),png));
   eq(identity.mine(f.hostToken).get("verified"),false);
   long appId=identity.submit(f.hostToken,appBody,png,png);
   denied(()->identity.submit(f.hostToken,appBody,png,png)); // Pending blocks duplicate submission.
   eq(((List<?>)identity.applications("pending",1).get("rows")).size()>=1,true);
   eq(identity.read(appId,"test","detail").get("name"),"受邀专家测试");
   identity.review(appId,map("status","rejected","reference","ref-rej","reason","证件模糊"),"test");
   eq(identity.mine(f.hostToken).get("verified"),false);
   long appId2=identity.submit(f.hostToken,appBody,png,png);
   // Even when live is turned back on, a still-pending submission does NOT relax official room permission.
   set(f.live,"enabled",true);
   denied(()->f.live.saveRoom(null,body,"test"));
   set(f.live,"enabled",false);
   identity.review(appId2,map("status","approved","reference","ref-ok","adult",false),"test");
   eq(identity.mine(f.hostToken).get("verified"),true);
   eq(identity.mine(f.hostToken).get("adult"),false);
   // Adult (18+) gate still blocks repeat submission once adult is confirmed while live is closed.
   f.live.recordVerification(f.other,map("status","approved","reference","test-adult","adult",true),"test");
   denied(()->identity.submit(f.otherToken,appBody,png,png));
  } catch (Exception ex) { throw new AssertionError(ex); } finally {
   try { set(f.live,"enabled",true); } catch (Exception ex) { throw new AssertionError(ex); }
  }
  long rid=id(f.live.saveRoom(null,body,"test").get("id"));
  eq(f.live.room(rid,false).get("officialShop"),true);
  Map<String,Object> upload=map("title","Scoped room upload","coverImage","/profile/local-test.png",
    "price","12","stock",1,"sizeText","12 cm","weightGrams","125","artCategory","陶瓷","goodsType","normal","tradeTerms",map("returnPolicy","seven_days","shippingPolicy","free"));
  Map<String,Object> draft=f.app.addRoomGoods(f.hostToken,rid,upload);
  eq(draft.get("merchantId"),platform);eq(draft.get("auditStatus"),"pending");
  Map<String,Object> form=f.app.liveItemForm(f.hostToken,rid,"pages/artistysj/goods_add",null);
  eq(((Map<?,?>)form.get("merchant")).get("merchantId"),platform);
  eq(form.get("canSetDistributionRate"),false);
  Map<String,Object> unauthorizedRate=new HashMap<>(upload);unauthorizedRate.put("distributionRate",60);
  denied(()->f.app.addRoomGoods(f.hostToken,rid,unauthorizedRate));
  denied(()->f.app.addRoomGoods(f.buyerToken,rid,upload));
  Map<String,Object> guestRoom=map("title","Guest auction","title_en","Guest","mode","auction","host_user_id",f.other,"storeOwnerUserId",f.host);
  long guest=id(f.live.saveRoom(null,guestRoom,"test").get("id"));
  eq(f.app.addRoomGoods(f.otherToken,guest,upload).get("merchantId"),own);
  eq(c.goods(guest,f.otherToken,1,String.valueOf(personal)).get("total"),1);
  eq(c.goods(guest,f.otherToken,1,String.valueOf(official)).get("total"),0);
  denied(()->f.app.addRoomGoods(f.hostToken,guest,upload));
  eq(f.db.count("SELECT merchant_id FROM live_official_room WHERE room_id=?",rid),platform);
  require(f.live.officialRooms().stream().noneMatch(r->id(r.get("id"))==rid),"Draft is public");
  f.live.control(rid,f.hostToken,false,"",map("action","preview"));
  require(f.live.officialRooms().stream().anyMatch(r->id(r.get("id"))==rid),"Preview not listed");
  eq(c.goods(rid,f.hostToken,1,String.valueOf(official)).get("total"),1);
  eq(c.goods(rid,f.hostToken,1,String.valueOf(personal)).get("total"),0);
  denied(()->c.goods(rid,f.buyerToken,1,""));
  eq(c.goods(f.room,f.hostToken,1,String.valueOf(official)).get("total"),0);
  Map<String,Object> forged=new HashMap<>(body);forged.put("officialShop",false);denied(()->f.live.saveRoom(rid,forged,"test"));
        f.db.update("UPDATE auc_app_config SET config_value=? WHERE config_key='auction.trade_rules'","{\"enabled\":true,\"base\":\"start_price\",\"refundAt\":\"offset\",\"paymentHours\":48,\"penaltyPercent\":100}");
  java.time.LocalDateTime start=java.time.LocalDateTime.now().plusDays(1);
  java.time.format.DateTimeFormatter date=java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
  Map<String,Object> lot=map("goodsId",official,"startPrice",10,"depositRatio",10,"bidIncrement",1,"startTime",start.format(date),"endTime",start.plusHours(1).format(date),"durationSeconds",90);
  long ms=start.atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();lot.put("liveStartAt",ms);lot.put("liveEndAt",ms+90000);
  Map<String,Object> storeLot=new HashMap<>(lot);storeLot.put("goodsId",personal);
  long storeAid=id(f.app.createSellerAuction(f.hostToken,storeLot).get("auctionId"));
  f.db.update("INSERT INTO auc_deposit(auction_id,user_id,amount,status) VALUES(?,?,1,'frozen')",storeAid,f.buyer);
  c.storeAuctionLink(guest,storeAid,f.otherToken,true);
  c.storeAuctionLink(guest,storeAid,f.otherToken,true);
  eq(LiveCatalogue.storeAuctionLinks(f.db,f.live.room(guest,false)).size(),1);
  denied(()->c.storeAuctionLink(rid,storeAid,f.hostToken,true));
  denied(()->c.storeAuctionLink(guest,storeAid,f.buyerToken,true));
  f.db.update("UPDATE auc_auction SET status='running' WHERE auction_id=?",storeAid);
  eq(LiveCatalogue.storeAuctionLinks(f.db,f.live.room(guest,false)).size(),1);
  eq(f.db.count("SELECT COUNT(*) FROM live_lot WHERE auction_id=?",storeAid),0);
  eq(f.db.count("SELECT COUNT(*) FROM auc_deposit WHERE auction_id=? AND status='frozen'",storeAid),1);
  f.live.control(guest,f.otherToken,false,"",map("action","preview"));
  f.live.control(guest,f.otherToken,false,"",map("action","start"));
  f.db.update("UPDATE auc_auction SET start_time=DATE_SUB(NOW(),INTERVAL 1 HOUR),end_time=DATE_ADD(NOW(),INTERVAL 1 HOUR) WHERE auction_id=?",storeAid);
  denied(()->f.live.control(guest,f.otherToken,false,"",map("action","switch","mode","shop")));
  f.db.update("UPDATE auc_auction SET end_time=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE auction_id=?",storeAid);
  eq(f.live.control(guest,f.otherToken,false,"",map("action","switch","mode","shop")).get("mode"),"shop");
  eq(f.live.control(guest,f.otherToken,false,"",map("action","switch","mode","auction")).get("mode"),"auction");
  f.db.update("UPDATE auc_auction SET end_time=DATE_ADD(NOW(),INTERVAL 1 HOUR) WHERE auction_id=?",storeAid);
  long winningBid=f.db.insert("INSERT INTO auc_bid(auction_id,user_id,amount,bid_no,status) VALUES(?,?,11,?,'won')",storeAid,f.buyer,UUID.randomUUID().toString());
  eq(f.mapper.recordStoreBidOrigin(winningBid,rid),0);
  eq(f.mapper.recordStoreBidOrigin(winningBid,guest),1);
  new com.ruoyi.auction.service.ShopFunds(f.db,f.tx).rate(own,20);
  long referred=f.db.insert("INSERT INTO auc_order(order_no,user_id,merchant_id,auction_id,order_type,goods_amount,freight_amount,pay_amount,address_snapshot) VALUES(?,?,?,?,'auction',11,0,11,'{}')",UUID.randomUUID().toString(),f.buyer,own,storeAid);
  com.ruoyi.auction.service.OrderSettlement.snapshot(f.mapper,map("orderId",referred,"merchantId",own,"orderType","auction"));
  eq(f.mapper.shopOrderSplit(referred).get("hostId"),f.other);
  c.storeAuctionLink(guest,storeAid,f.otherToken,false);
  eq(LiveCatalogue.storeAuctionLinks(f.db,f.live.room(guest,false)).size(),0);
  denied(()->c.createLot(rid,f.otherToken,lot));
  long aid=id(c.createLot(rid,f.hostToken,lot).get("auctionId"));
  eq(f.db.count("SELECT COUNT(*) FROM live_lot WHERE room_id=? AND auction_id=?",rid,aid),1);
  Map<String,Object> wrong=new HashMap<>(lot);wrong.put("goodsId",personal);denied(()->c.createLot(rid,f.hostToken,wrong));
  // No ordinary seller endpoint receives implicit access to platform inventory.
  denied(()->f.app.createSellerAuction(f.hostToken,lot));
  f.live.control(rid,f.hostToken,false,"",map("action","start"));
  long marketRoom=id(f.live.saveRoom(null,map("title","第三方橱窗验收","title_en","Marketplace showcase","host_user_id",f.host,"mode","auction"),"fixture").get("id"));
  f.live.control(marketRoom,f.hostToken,false,"fixture",map("action","start"));
  c.storeAuctionLink(marketRoom,aid,f.hostToken,true,true);
  f.db.update("UPDATE auc_auction SET start_time=DATE_SUB(NOW(),INTERVAL 1 HOUR),end_time=DATE_ADD(NOW(),INTERVAL 1 HOUR) WHERE auction_id=?",aid);
  for(String state:List.of("running","paused")){
   f.db.update("UPDATE auc_auction SET status=? WHERE auction_id=?",state,aid);
   denied(()->f.live.control(marketRoom,f.hostToken,false,"fixture",map("action","switch","mode","shop")));
  }
  f.db.update("UPDATE auc_auction SET status='running',end_time=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE auction_id=?",aid);
  eq(f.live.control(marketRoom,f.hostToken,false,"fixture",map("action","switch","mode","shop")).get("mode"),"shop");
  f.db.update("UPDATE auc_auction SET status='preview' WHERE auction_id=?",aid);
  denied(()->f.live.control(rid,f.otherToken,false,"",map("action","switch","mode","shop")));
  denied(()->f.live.control(rid,null,true,"test",map("action","switch","mode","appraisal")));
  f.live.control(rid,f.hostToken,false,"",map("action","switch","mode","shop"));
  long goods=LiveShopChecks.goods(f,platform,"normal","approved"),other=LiveShopChecks.goods(f,own,"normal","approved");
  s.attach(rid,f.hostToken,map("goodsId",goods,"enabled",true));
  denied(()->s.attach(rid,f.hostToken,map("goodsId",other,"enabled",true)));
  long address=f.db.insert("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,province,city,district,detail,is_default) VALUES(?,'Test','13800000000','北京','北京','朝阳','Local only',1)",f.buyer);
  Map<String,Object> order=s.purchase(rid,f.buyerToken,UUID.randomUUID().toString(),map("addressId",address,"items",Arrays.asList(map("goodsId",goods,"quantity",1)),"quotedTotal","10.00")).get(0);
  eq(f.db.count("SELECT merchant_id FROM auc_order WHERE order_id=?",order.get("orderId")),platform);
  eq(f.db.count("SELECT stock FROM auc_goods WHERE goods_id=?",goods),0);
  // Reassigning a preview host revokes the previous host without granting platform ownership.
  f.db.update("UPDATE live_room SET status='preview' WHERE id=?",rid);
  Map<String,Object> changed=new HashMap<>(body);changed.put("mode","shop");changed.put("host_user_id",f.other);f.live.saveRoom(rid,changed,"test");
  denied(()->s.goods(rid,f.hostToken,true,1,""));eq(s.goods(rid,f.otherToken,true,1,String.valueOf(goods)).get("total"),0);
  eq(s.goods(rid,f.otherToken,false,1,String.valueOf(goods)).get("total"),1);
  eq(s.goods(rid,f.buyerToken,false,1,String.valueOf(goods)).get("total"),0);
  f.db.update("UPDATE live_room SET status='ended' WHERE id=?",rid);
  require(f.live.officialRooms().stream().noneMatch(r->id(r.get("id"))==rid),"Empty ended room is public");
  f.db.update("UPDATE auc_goods SET stock=2,status='on_sale' WHERE goods_id=?",goods);
  s.importGoods(rid,f.otherToken);
  require(f.live.officialRooms().stream().anyMatch(r->id(r.get("id"))==rid&&id(r.get("shopCount"))>0),"Official offline shelf must remain discoverable");
  require(f.live.storeRooms(platform).stream().anyMatch(r->id(r.get("id"))==rid),"Official shelf missing from platform shop");
  require(f.live.storeRooms(own).stream().noneMatch(r->id(r.get("id"))==rid),"Official shelf must not leak into the host personal shop");
  eq(f.db.count("SELECT COUNT(*) FROM live_shop_goods WHERE room_id=? AND goods_id=?",rid,other),0);
  long offlineOrder=id(s.purchase(rid,f.buyerToken,UUID.randomUUID().toString(),map("addressId",address,"items",Arrays.asList(map("goodsId",goods,"quantity",1)),"quotedTotal","10.00")).get(0).get("orderId"));
  eq(f.db.count("SELECT merchant_id FROM auc_order WHERE order_id=?",offlineOrder),platform);
  f.db.update("UPDATE live_room SET status='cancelled' WHERE id=?",rid);
  require(f.live.officialRooms().stream().noneMatch(r->id(r.get("id"))==rid)&&f.live.storeRooms(platform).stream().noneMatch(r->id(r.get("id"))==rid),"Archived official shelf is public");
  denied(()->s.importGoods(rid,f.otherToken));
  denied(()->f.app.addRoomGoods(f.otherToken,rid,upload));
  com.ruoyi.auction.service.AuctionAdminService admin=new com.ruoyi.auction.service.AuctionAdminService();
  try { set(admin,"mapper",f.mapper);set(admin,"liveStore",f.db); }
  catch(Exception ex){throw new AssertionError(ex);}
  f.db.update("UPDATE auc_auction SET status='running' WHERE auction_id=?",aid);
  f.db.update("UPDATE live_room SET active_auction_id=? WHERE id=?",aid,rid);
  f.db.update("UPDATE auc_user SET balance=balance-5,frozen_balance=frozen_balance+5 WHERE user_id=?",f.buyer);
  long before=f.db.count("SELECT CAST(balance*100 AS SIGNED) FROM auc_user WHERE user_id=?",f.buyer);
  f.db.update("INSERT INTO auc_deposit(auction_id,user_id,amount,status) VALUES(?,?,5,'frozen')",aid,f.buyer);
  for(int i=0;i<2;i++)admin.action("goods",official,map("action","force_remove"),"test");
  eq(f.db.one("SELECT status FROM auc_auction WHERE auction_id=?",aid).get("status"),"cancelled");
  eq(f.db.count("SELECT COUNT(*) FROM auc_goods WHERE goods_id=? AND status='off_sale' AND storefront_hidden=1",official),1);
  eq(f.db.count("SELECT COUNT(*) FROM live_room WHERE id=? AND active_auction_id IS NOT NULL",rid),0);
  eq(f.db.count("SELECT COUNT(*) FROM auc_deposit WHERE auction_id=? AND status='released'",aid),1);
  eq(f.db.count("SELECT CAST(balance*100 AS SIGNED) FROM auc_user WHERE user_id=?",f.buyer),before+500);
  eq(f.db.count("SELECT COUNT(*) FROM auc_order WHERE order_id=?",offlineOrder),1);
 }
}
