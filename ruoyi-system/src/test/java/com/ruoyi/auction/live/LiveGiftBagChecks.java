package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import com.ruoyi.auction.service.PhoneVerification;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Synthetic ledger transactions on the isolated loopback test database only. */
public class LiveGiftBagChecks {
    final LiveGiftWalletChecks f=new LiveGiftWalletChecks();LiveGiftBag bag;LiveAgreements agreements;PhoneVerification phones;String terms;long a,b;
    public static void main(String[]args)throws Exception{
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback test database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveGiftBagChecks t=new LiveGiftBagChecks();t.f.setup(args[0]);t.f.prepare();
        String sql=Files.readString(Paths.get("deploy/database/migrations/20261116-live-gift-bag.sql"));
        for(int i=0;i<2;i++)for(String part:sql.split(";"))if(!part.trim().isEmpty())t.f.db.update(part);
        t.bag=new LiveGiftBag();t.bag.db=t.f.db;t.bag.live=t.f.live;t.bag.orders=t.f.mapper;t.bag.wallet=t.f.wallet;t.bag.commerce=t.f.commerce;
        t.runtimeProxy();
        t.roomAccessChecks();
        Map<String,Object>config=t.f.db.one("SELECT payload,revision,updated_by FROM auc_feature_config WHERE id=1");
        try{CommerceFeatureConfig c=new CommerceFeatureConfig();c.db=t.f.db;Map<String,Object>v=c.read();v.put("giftCommissionRate","10");c.save(v,"local-gift-bag-test");t.flow();t.concurrent();t.ruleGuards();t.chatOnlyGift();}
        finally{t.f.db.update("UPDATE auc_feature_config SET payload=?,revision=?,updated_by=? WHERE id=1",config.get("payload"),config.get("revision"),config.get("updated_by"));}
        System.out.println("PASS gift bag: real Spring CGLIB transaction proxies, published dynamic agreements, unaccepted/stale/missing consent and phone guards with no debit, repeatable migration, multi-product purchase and quantity, account-first and credit funding, no income on purchase, FIFO snapshot-priced stock, exact-once recipient net income/events, duplicate/lost-response recovery, request-payload mismatch, all-or-nothing stock/balance rollback, stock exhaustion, scoped inventory, KYC/self-gift/closed-room/terms/price guards, chargeback holds, concurrent duplicate requests and competing final stock, synthetic payments only");
    }
    long product(String value){return id(f.run(()->f.live.saveProduct(null,map("kind","gift","name","礼包测试","name_en","Bag fixture","price",value,"enabled",true),"test")).get("id"));}
    void chatOnlyGift(){
        long buyer=f.user("江一"),sameSurname=f.user("江二");f.adult(buyer);f.adult(sameSurname);
        Map<String,Object> product=f.run(()->f.live.saveProduct(null,map("kind","gift","name","小心心","name_en","Heart","price","0.10","image","/profile/heart.png","enabled",true,"effect","chat_only","animation_url","/profile/unused.mp4","broadcast",true),"test"));
        long pid=id(product.get("id"));
        eq(yes(product.get("broadcast")),false);
        f.moneyEq(buy(buyer,request(List.of(item(pid,3,"0.10")))).get("amount"),"0.30");
        for(int n=0;n<3;n++)send(buyer,request(List.of(item(pid,1,"0.10"))));
        eq(remaining(buyer,pid),0);
        f.moneyEq(buy(sameSurname,request(List.of(item(pid,1,"0.10")))).get("amount"),"0.10");
        send(sameSurname,request(List.of(item(pid,1,"0.10"))));
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='gift' AND payload->>'$.effect'='chat_only' AND payload->>'$.animation_url'='' AND payload->>'$.image'='/profile/heart.png'",f.room),4);
        List<Map<String,Object>> rows=f.db.list("SELECT payload->>'$.nickname' nickname,payload->>'$.senderKey' senderKey,payload FROM live_event WHERE room_id=? AND kind='gift' AND payload->>'$.name'='小心心' ORDER BY id DESC LIMIT 4",f.room);
        String keyB=String.valueOf(rows.get(0).get("senderKey")),keyA=String.valueOf(rows.get(1).get("senderKey"));
        require(keyA.matches("s_[0-9a-f]{16}")&&keyB.matches("s_[0-9a-f]{16}"),"Opaque senderKey required");
        require(!keyA.equals(keyB),"Distinct same-surname buyers must get distinct senderKey values");
        eq(rows.get(0).get("nickname"),"江***");eq(rows.get(1).get("nickname"),"江***");
        eq(rows.get(2).get("senderKey"),keyA);eq(rows.get(3).get("senderKey"),keyA);
        for(Map<String,Object> row:rows){String raw=String.valueOf(row.get("payload"));require(!raw.contains("\"userId\"")&&!raw.contains("\"user_id\"")&&!keyA.contains(String.valueOf(buyer))&&!keyB.contains(String.valueOf(sameSurname)),"Gift payload must not leak userId");}
        require(!f.commerce.senderKey(f.room,buyer).equals(f.commerce.senderKey(f.room+1,buyer)),"senderKey must stay room-scoped");
        System.out.println("PASS persisted host follows across rooms and chat-only gifts: 4 deliveries with opaque room-scoped senderKey separating same-surname buyers");
    }
    Map<String,Object> item(long pid,int qty,String price){return map("productId",pid,"quantity",qty,"price",price);}
    <T>T proxy(T target){
        ProxyFactory factory=new ProxyFactory(target);factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(f.tx.getTransactionManager(),new AnnotationTransactionAttributeSource()));
        return (T)factory.getProxy();
    }
    void runtimeProxy()throws Exception{
        LiveStore store=proxy(f.db);
        f.live.db=store;
        f.commerce.db=store;
        bag.db=store;
        agreements=new LiveAgreements();agreements.db=f.db;f.live.agreements=agreements;
        require(Boolean.TRUE.equals(agreements.bundle().get("ready")),"Publish the three isolated test agreements before running");
        terms=String.valueOf(agreements.bundle().get("version"));
        phones=new PhoneVerification();set(phones,"db",f.db);set(phones,"enabled",false);f.live.phones=phones;
        bag.live=proxy(f.live);
        require(bag.live!=f.live&&bag.live.agreements==null,"Regression must use the actual Spring CGLIB shell with uninitialized fields");
        require(bag.live.phones==null,"Phone dependency must also be absent on the proxy shell");
        bag.agreements=proxy(agreements);bag.phones=proxy(phones);bag=proxy(bag);
        System.out.println("Proxy fixture: target has published agreements "+terms+", CGLIB shell agreements=null");
    }
    void roomAccessChecks() throws Exception {
        LiveService live=proxy(f.live);
        String expired=f.token(f.other);
        f.db.update("UPDATE auc_user_token SET expires_at=NOW()-INTERVAL 1 HOUR WHERE token_hash=SHA2(?,256)",expired);
        for(String token:new String[]{null,expired}) {
            Map<String,Object> guest=live.view(f.room,token,false);
            eq(guest.get("manager"),false);
            eq(guest.containsKey("myGiftMembership"),false);
            eq(guest.containsKey("mine"),false);
            eq(guest.containsKey("entries"),false);
        }
        Map<String,Object> member=live.view(f.room,f.buyerToken,false);
        eq(member.get("manager"),false);
        eq(member.get("followingHost"),false);
        eq(((Map<?,?>)member.get("room")).containsKey("host_user_id"),false);
        live.followHost(f.room,f.buyerToken,true);
        live.followHost(f.room,f.buyerToken,true);
        eq(f.mapper.countFollow(f.buyer,"user",f.host),1);
        long second=id(live.saveRoom(null,map("title","同主播测试","title_en","Same host","host_user_id",f.host,"mode","general"),"fixture").get("id"));
        live.control(second,null,true,"fixture",map("action","start"));
        eq(live.view(second,f.buyerToken,false).get("followingHost"),true);
        eq(live.view(second,f.otherToken,false).get("followingHost"),false);
        live.followHost(second,f.buyerToken,false);
        eq(live.view(f.room,f.buyerToken,false).get("followingHost"),false);
        denied(()->live.followHost(f.room,f.hostToken,true));
        denied(()->live.followHost(f.room,null,true));
        live.control(second,null,true,"fixture",map("action","end"));
        f.moneyEq(((Map<?,?>)member.get("myGiftMembership")).get("points"),"0");
        eq(member.containsKey("entries"),false);
        eq(live.view(f.room,f.hostToken,false).get("manager"),true);
        f.tx.execute(tx->{
            f.live.restrict(f.room,null,true,"fixture",map("userId",f.buyer,"blocked",true,"reason","fixture"));
            denied(()->live.view(f.room,f.buyerToken,false));
            denied(()->live.events(f.room,0,f.buyerToken));
            tx.setRollbackOnly();
            return null;
        });
    }
    Map<String,Object> request(List<Map<String,Object>>items){return map("requestKey",UUID.randomUUID().toString(),"items",items,"source","auto","accepted",true,"termsVersion",terms);}
    Map<String,Object> buy(long uid,Map<String,Object>b){return f.run(()->bag.purchase(uid,f.room,b));}
    Map<String,Object> send(long uid,Map<String,Object>b){return f.run(()->bag.send(uid,f.room,b));}
    long remaining(long uid,long pid){return f.db.count("SELECT COALESCE(SUM(remaining),0) FROM live_gift_bag_lot WHERE user_id=? AND product_id=?",uid,pid);}
    Object balance(long uid){return f.mapper.selectUserById(uid).get("balance");}
    void rejected(Runnable call,String message){try{call.run();}catch(com.ruoyi.common.exception.ServiceException e){eq(e.getMessage(),message);return;}throw new AssertionError("Expected rejection: "+message);}
    void ruleGuards()throws Exception{
        long uid=f.user("代理协议回归测试"),pid=product("1");f.adult(uid);
        Map<String,Object> declined=request(List.of(item(pid,5,"1")));declined.put("accepted",false);
        rejected(()->buy(uid,declined),"请阅读并同意服务协议与隐私政策");
        Map<String,Object> stale=request(List.of(item(pid,5,"1")));stale.put("termsVersion",TERMS_VERSION);
        rejected(()->buy(uid,stale),"协议版本已更新，请刷新后重新阅读并确认");
        Map<String,Object> missing=request(List.of(item(pid,5,"1")));missing.remove("termsVersion");
        rejected(()->buy(uid,missing),"协议版本已更新，请刷新后重新阅读并确认");
        set(phones,"enabled",true);
        try{
            Map<String,Object> purchase=request(List.of(item(pid,5,"1")));
            rejected(()->buy(uid,purchase),"请先完成手机号验证");
            f.moneyEq(balance(uid),"10000");eq(remaining(uid,pid),0);
            eq(f.db.count("SELECT COUNT(*) FROM auc_order WHERE user_id=?",uid),0);
            eq(f.db.count("SELECT COUNT(*) FROM live_agreement_acceptance WHERE user_id=?",uid),0);
            String phone=String.valueOf(f.mapper.selectUserById(uid).get("phone"));
            f.db.update("INSERT INTO auc_phone_verified(user_id,phone) VALUES(?,?)",uid,phone);
            Map<String,Object> paid=buy(uid,purchase);eq(buy(uid,purchase).get("orderId"),paid.get("orderId"));
            f.moneyEq(balance(uid),"9995");eq(remaining(uid,pid),5);
            eq(f.db.count("SELECT COUNT(*) FROM live_agreement_acceptance WHERE user_id=? AND context='appraisal'",uid),2);
            Map<String,Object> delivery=request(List.of(item(pid,1,"1")));
            delivery.put("accepted",false);rejected(()->send(uid,delivery),"请阅读并同意服务协议与隐私政策");
            delivery.put("accepted",true);delivery.put("termsVersion",TERMS_VERSION);rejected(()->send(uid,delivery),"协议版本已更新，请刷新后重新阅读并确认");
            delivery.put("termsVersion",terms);f.db.update("DELETE FROM auc_phone_verified WHERE user_id=?",uid);
            rejected(()->send(uid,delivery),"请先完成手机号验证");eq(remaining(uid,pid),5);
            f.db.update("INSERT INTO auc_phone_verified(user_id,phone) VALUES(?,?)",uid,phone);
            Map<String,Object> sent=send(uid,delivery);eq(send(uid,delivery).get("requestKey"),sent.get("requestKey"));
            f.moneyEq(balance(uid),"9995");eq(remaining(uid,pid),4);
            eq(f.db.count("SELECT COUNT(*) FROM live_gift_bag_action WHERE user_id=?",uid),2);
            eq(f.db.count("SELECT COUNT(*) FROM live_entry WHERE user_id=? AND product_id=? AND status='completed'",uid,pid),1);
        }finally{set(phones,"enabled",false);}
    }
    void flow()throws Exception{
        a=product("2.50");b=product("7.25");Map<String,Object>purchase=request(Arrays.asList(item(a,3,"2.50"),item(b,2,"7.25")));
        denied(()->buy(f.buyer,purchase));f.adult(f.buyer);f.adult(f.other);f.adult(f.host);
        Map<String,Object> bad=request(List.of(item(a,1,"0.01")));denied(()->buy(f.buyer,bad));
        bad.put("items",List.of(item(a,0,"2.50")));denied(()->buy(f.buyer,bad));
        bad.put("items",List.of(item(a,1,"2.50"),item(a,1,"2.50")));denied(()->buy(f.buyer,bad));
        bad.put("items",List.of(item(a,1,"2.50")));bad.put("accepted",false);denied(()->buy(f.buyer,bad));
        denied(()->buy(f.host,purchase));
        Map<String,Object>paid=buy(f.buyer,purchase);eq(paid.get("source"),"balance");f.moneyEq(paid.get("amount"),"22");f.moneyEq(balance(f.buyer),"9978");eq(remaining(f.buyer,a),3);eq(remaining(f.buyer,b),2);
        f.moneyEq(LiveGiftMembership.points(f.db,f.room,f.buyer),"0");
        eq(f.db.count("SELECT COUNT(*) FROM auc_order_settlement WHERE order_id=?",paid.get("orderId")),0);f.moneyEq(new LiveIncome(f.db).balance(f.host).get("available"),"0");
        eq(buy(f.buyer,purchase).get("orderId"),paid.get("orderId"));f.moneyEq(balance(f.buyer),"9978");
        eq(bag.result(f.buyer,String.valueOf(purchase.get("requestKey"))).get("found"),true);eq(bag.result(f.other,String.valueOf(purchase.get("requestKey"))).get("found"),false);
        purchase.put("source","gift_credit");denied(()->buy(f.buyer,purchase));purchase.put("source","auto");
        Map<String,Object>sending=request(Arrays.asList(item(a,1,"2.50"),item(b,1,"7.25")));
        Map<String,Object>sent=send(f.buyer,sending);eq(remaining(f.buyer,a),2);eq(remaining(f.buyer,b),1);f.moneyEq(balance(f.buyer),"9978");f.moneyEq(new LiveIncome(f.db).balance(f.host).get("available"),"8.77");
        eq(send(f.buyer,sending).get("requestKey"),sent.get("requestKey"));eq(remaining(f.buyer,a),2);f.moneyEq(new LiveIncome(f.db).balance(f.host).get("available"),"8.77");
        f.moneyEq(LiveGiftMembership.points(f.db,f.room,f.buyer),"2");
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='gift' AND payload->>'$.memberLevel'='1'",f.room),2);
        eq(f.db.count("SELECT COUNT(*) FROM live_gift_bag_delivery d JOIN live_entry e ON e.id=d.entry_id WHERE e.user_id=?",f.buyer),2);
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='gift'",f.room),2);
        denied(()->send(f.other,request(List.of(item(a,1,"2.50")))));
        long absent=product("1");denied(()->send(f.buyer,request(Arrays.asList(item(a,1,"2.50"),item(absent,1,"1")))));eq(remaining(f.buyer,a),2);
        f.db.update("UPDATE live_product SET price=99,enabled=0 WHERE id=?",a);send(f.buyer,request(List.of(item(a,1,"99"))));eq(remaining(f.buyer,a),1);
        f.moneyEq(f.db.one("SELECT amount FROM live_entry WHERE user_id=? AND product_id=? ORDER BY id DESC LIMIT 1",f.buyer,a).get("amount"),"2.50");
        f.db.update("UPDATE live_room SET status='ended' WHERE id=?",f.room);denied(()->send(f.buyer,request(List.of(item(a,1,"2.50")))));eq(remaining(f.buyer,a),1);
        // A committed request remains queryable/replayable after the room closes.
        eq(send(f.buyer,sending).get("requestKey"),sending.get("requestKey"));f.db.update("UPDATE live_room SET status='live' WHERE id=?",f.room);
        long scoped=product("3");f.db.update("UPDATE live_product SET room_id=? WHERE id=?",f.room,scoped);buy(f.buyer,request(List.of(item(scoped,1,"3"))));
        long otherRoom=id(f.run(()->f.live.saveRoom(null,map("title","异地礼包测试","title_en","Other bag room","host_user_id",f.host,"mode","appraisal"),"test")).get("id"));f.db.update("UPDATE live_room SET status='live',gifts_enabled=1 WHERE id=?",otherRoom);
        denied(()->f.run(()->bag.send(f.buyer,otherRoom,request(List.of(item(scoped,1,"3"))))));eq(remaining(f.buyer,scoped),1);
        f.run(()->bag.send(f.buyer,otherRoom,request(List.of(item(a,1,"2.50")))));eq(remaining(f.buyer,a),0);
        membershipChecks(otherRoom);
        // Insufficient account balance falls back to one funded credit balance, never mixes funds.
        f.db.update("UPDATE auc_user SET balance=1 WHERE user_id=?",f.other);Map<String,Object>recharge=f.recharge(f.other,"20");String funding=f.receive(f.other,recharge,null);
        long creditProduct=product("5");Map<String,Object>creditBuy=buy(f.other,request(List.of(item(creditProduct,2,"5"))));eq(creditBuy.get("source"),"gift_credit");f.moneyEq(f.credit(f.other),"10");f.moneyEq(balance(f.other),"1");
        f.db.update("UPDATE auc_sqb_payment SET status='review' WHERE payment_no=?",funding);denied(()->send(f.other,request(List.of(item(creditProduct,1,"5")))));eq(remaining(f.other,creditProduct),2);
        f.db.update("UPDATE auc_sqb_payment SET status='completed' WHERE payment_no=?",funding);send(f.other,request(List.of(item(creditProduct,1,"5"))));eq(remaining(f.other,creditProduct),1);
        long orders=f.db.count("SELECT COUNT(*) FROM auc_order WHERE user_id=?",f.other);denied(()->buy(f.other,request(List.of(item(creditProduct,3,"5")))));eq(f.db.count("SELECT COUNT(*) FROM auc_order WHERE user_id=?",f.other),orders);f.moneyEq(f.credit(f.other),"10");
    }
    void membershipChecks(long otherRoom) {
        f.moneyEq(LiveGiftMembership.points(f.db,otherRoom,f.buyer),"1");
        int next=1;
        for(int threshold:LiveGiftMembership.THRESHOLDS) {
            BigDecimal cutoff=BigDecimal.valueOf(threshold);
            eq(LiveGiftMembership.level(cutoff.subtract(new BigDecimal("0.01"))),next-1);
            eq(LiveGiftMembership.level(cutoff),next++);
        }
        long pid=product("1");
        f.db.update("UPDATE live_product SET points=500,broadcast=1 WHERE id=?",pid);
        buy(f.buyer,request(List.of(item(pid,1,"1"))));
        send(f.buyer,request(List.of(item(pid,1,"1"))));
        eq(LiveGiftMembership.level(LiveGiftMembership.points(f.db,f.room,f.buyer)),3);
        f.moneyEq(LiveGiftMembership.points(f.db,otherRoom,f.buyer),"1");
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='gift' AND payload->>'$.memberLevel'='3'",f.room),1);
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='gift' AND JSON_CONTAINS_PATH(payload,'one','$.memberLevel')=0",otherRoom),1);
        f.run(()->{f.live.chat(f.room,f.buyerToken,map("text","等级验证","memberLevel",5));return null;});
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=? AND kind='chat' AND payload->>'$.memberLevel'='3'",f.room),1);
        LiveCatalogue catalogue=new LiveCatalogue();catalogue.live=f.live;catalogue.db=f.db;
        List<Map<String,Object>> rows=(List<Map<String,Object>>)catalogue.adminRanking(f.room,"all",1).get("rows");
        eq(rows.get(0).get("memberLevel"),3);
        eq(rows.get(0).containsKey("giftScore"),false);
        for(String status:List.of("pending_payment","refunded","cancelled"))
            f.db.update("INSERT INTO live_entry(room_id,user_id,kind,status,request_key,duration_seconds,points) VALUES(?,?,'gift',?,UUID(),0,10000)",otherRoom,f.buyer,status);
        f.db.update("INSERT INTO live_entry(room_id,user_id,kind,status,request_key,duration_seconds,points) VALUES(?,?,'paid','completed',UUID(),0,10000)",otherRoom,f.buyer);
        f.moneyEq(LiveGiftMembership.points(f.db,otherRoom,f.buyer),"1");
        System.out.println("PASS room honours: tier boundaries, historic totals, sender/room scope, broadcast isolation, chat, ranking, delivery replay, excluded service and incomplete/refunded gifts");
    }
    void concurrent()throws Exception{
        long p=product("1");Map<String,Object>request=request(List.of(item(p,1,"1")));ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            CountDownLatch go=new CountDownLatch(1);Callable<Object>buy=()->{go.await();return buy(f.buyer,request).get("orderId");};Future<Object>x=pool.submit(buy),y=pool.submit(buy);go.countDown();eq(x.get(20,TimeUnit.SECONDS),y.get(20,TimeUnit.SECONDS));eq(remaining(f.buyer,p),1);
            CountDownLatch sendGo=new CountDownLatch(1);Callable<Boolean>send=()->{sendGo.await();try{send(f.buyer,request(List.of(item(p,1,"1"))));return true;}catch(com.ruoyi.common.exception.ServiceException e){return false;}};
            Future<Boolean>a=pool.submit(send),b=pool.submit(send);sendGo.countDown();require(a.get(20,TimeUnit.SECONDS)!=b.get(20,TimeUnit.SECONDS),"Exactly one final-stock delivery must succeed");eq(remaining(f.buyer,p),0);
            eq(f.db.count("SELECT COUNT(*) FROM live_entry WHERE user_id=? AND product_id=? AND status='completed'",f.buyer,p),1);
            buy(f.buyer,request(List.of(item(p,1,"1"))));Map<String,Object>same=request(List.of(item(p,1,"1")));CountDownLatch duplicate=new CountDownLatch(1);Callable<Object>deliver=()->{duplicate.await();return send(f.buyer,same).get("requestKey");};Future<Object>c=pool.submit(deliver),d=pool.submit(deliver);duplicate.countDown();eq(c.get(20,TimeUnit.SECONDS),d.get(20,TimeUnit.SECONDS));eq(remaining(f.buyer,p),0);
        }finally{pool.shutdownNow();}
    }
}
