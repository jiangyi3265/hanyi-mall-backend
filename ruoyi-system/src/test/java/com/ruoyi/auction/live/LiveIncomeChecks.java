package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import com.ruoyi.auction.service.AuctionAdminService;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Real isolated SQL transactions; no provider calls, customers, or bank transfers. */
public class LiveIncomeChecks {
    final LiveFlowChecks f=new LiveFlowChecks(); CommerceFeatureConfig config;LiveIncome income;AuctionAdminService admin;
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveIncomeChecks t=new LiveIncomeChecks();t.f.setup(args[0]);
        String sql=Files.readString(Paths.get("deploy/database/migrations/20261114-live-income.sql"));
        for(int i=0;i<2;i++)for(String part:sql.split(";"))if(!part.trim().isEmpty())t.f.db.update(part);
        t.config=new CommerceFeatureConfig();t.config.db=t.f.db;t.income=new LiveIncome(t.f.db);
        t.admin=new AuctionAdminService();set(t.admin,"mapper",t.f.mapper);set(t.admin,"liveStore",t.f.db);set(t.admin,"shopFunds",new com.ruoyi.auction.service.ShopFunds(t.f.db,t.f.tx));
        Map<String,Object> prior=t.f.db.one("SELECT payload,revision,updated_by FROM auc_feature_config WHERE id=1");
        try {t.flow();t.f.setup(args[0]);t.concurrency();}
        finally {t.f.db.update("UPDATE auc_feature_config SET payload=?,revision=?,updated_by=? WHERE id=1",prior.get("payload"),prior.get("revision"),prior.get("updated_by"));}
        System.out.println("PASS service income: repeatable migration; 1..99% rates and decimals; three independent rates; revision protection; omitted rates preserved; order snapshot survives config/host changes; gift and completed appraisal net credit once; unpaid/unserved/refunded orders no income; settlement mismatch rolls back; no ordinary-wallet credit; zero-fee withdrawal, spoofing rejected, insufficient own income, approval/payment/rejection states, full rejection release, duplicate protection, concurrent insufficient-funds exclusion; synthetic payments only");
    }
    void rates(String a,String b,String c){Map<String,Object> m=config.read();m.put("liveCommissionRate",a);m.put("giftCommissionRate",b);m.put("imageCommissionRate",c);config.save(m,"local-test");}
    void amount(Object a,String b){eq(new BigDecimal(a.toString()).compareTo(new BigDecimal(b)),0);}
    Object balance(long uid){return income.balance(uid).get("available");}
    long gift(String price){return id(f.live.saveProduct(null,map("kind","gift","name","收入隔离测试","name_en","Synthetic income test","price",price,"enabled",true),"test").get("id"));}
    void adult(){f.live.verify(f.buyer,map("status","approved","reference","synthetic","adult",true),"test");}
    long oid(long eid){return id(f.entry(eid).get("order_id"));}
    Map<String,Object> settlement(long eid){return f.db.one("SELECT * FROM auc_order_settlement WHERE order_id=?",oid(eid));}
    Map<String,Object> withdrawal(String amount){Map<String,Object>b=LiveIncome.quote(amount);b.putAll(map("fundSource","live_income","accountName","合成账户","bankName","测试银行","bankAccount","0000000000000000"));return b;}
    long withdraw(String token,String amount){return id(f.run(()->f.app.withdraw(token,withdrawal(amount))).get("withdrawalId"));}
    void review(long wid,String action){f.run(()->{admin.action("withdrawals",wid,map("action",action,"reason","本地测试驳回"),"test");return null;});}
    void flow(){
        rates("1","99","12.34");amount(config.read().get("imageCommissionRate"),"12.34");
        for(String invalid:List.of("0","100","-1","1.111","NaN")){Map<String,Object> bad=config.read();bad.put("giftCommissionRate",invalid);denied(()->config.save(bad,"test"));}
        Map<String,Object> stale=config.read();rates("11","12","13");denied(()->config.save(stale,"test"));
        Map<String,Object> oldClient=config.read();for(String k:CommerceFeatureConfig.COMMISSIONS)oldClient.remove(k);config.save(oldClient,"test");amount(config.read().get("giftCommissionRate"),"12");
        Map<String,Object> empty=config.read();empty.put("giftCommissionRate",null);denied(()->config.save(empty,"test"));
        adult();long product=gift("10.01"),eid=id(f.apply(f.buyerToken,"gift",product,"10.01").get("id"));
        Map<String,Object>s=settlement(eid);amount(s.get("commission_rate"),"12");amount(s.get("commission_amount"),"1.20");amount(s.get("net_amount"),"8.81");
        amount(balance(f.host),"0");Object ordinary=f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.host).get("balance");
        rates("50","50","50");f.db.update("UPDATE live_room SET host_user_id=? WHERE id=?",f.other,f.room);
        f.pay(eid,f.buyerToken);f.lifecycle.advance(f.room);f.commerce.complete(f.entry(eid));amount(balance(f.host),"8.81");amount(balance(f.other),"0");
        eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid(eid)),1L);
        eq(f.db.count("SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_no=?","SETTLE_"+oid(eid)),0L);
        eq(f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.host).get("balance"),ordinary);
        f.db.update("UPDATE live_room SET host_user_id=? WHERE id=?",f.host,f.room);rates("11","12","13");
        long paid=id(f.apply(f.buyerToken,"paid",f.tier,"19.90").get("id"));f.pay(paid,f.buyerToken);amount(balance(f.host),"8.81");
        f.action(paid,"invite");f.cloud(paid);f.live.connected(f.room,paid,f.buyerToken);f.live.connected(f.room,paid,f.hostToken);f.action(paid,"hangup");
        amount(settlement(paid).get("commission_amount"),"2.19");amount(balance(f.host),"26.52");
        long cancelled=id(f.apply(f.buyerToken,"paid",f.tier,"19.90").get("id"));Object buyerBefore=f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.buyer).get("balance");f.pay(cancelled,f.buyerToken);
        f.run(()->{f.live.queueAction(f.room,cancelled,f.buyerToken,false,"test",map("action","cancel"));return null;});f.lifecycle.advance(f.room);eq(f.entry(cancelled).get("status"),"refunded");amount(balance(f.host),"26.52");eq(f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.buyer).get("balance"),buyerBefore);
        // Corrupt settlement must roll back completion and the income journal together.
        long damaged=id(f.apply(f.buyerToken,"gift",product,"10.01").get("id"));f.run(()->f.app.createPayment(f.buyerToken,oid(damaged),map("channel","balance")));
        f.db.update("UPDATE auc_order_settlement SET commission_amount=9.99 WHERE order_id=?",oid(damaged));denied(()->f.run(()->{f.commerce.complete(f.entry(damaged));return null;}));
        eq(f.db.one("SELECT status FROM auc_order WHERE order_id=?",oid(damaged)).get("status"),"pending_shipment");amount(balance(f.host),"26.52");
        f.db.update("UPDATE auc_order_settlement SET commission_amount=1.20 WHERE order_id=?",oid(damaged));
        Map<String,Object> spoof=withdrawal("1");spoof.put("feeRate","3");denied(()->f.run(()->f.app.withdraw(f.hostToken,spoof)));
        Map<String,Object> source=withdrawal("1");source.put("fundSource","unknown");denied(()->f.run(()->f.app.withdraw(f.hostToken,source)));
        denied(()->withdraw(f.otherToken,"1"));denied(()->withdraw(f.hostToken,"100"));
        long first=withdraw(f.hostToken,"10");amount(balance(f.host),"16.52");amount(income.balance(f.host).get("frozen"),"10");
        Map<String,Object>w=admin.get("withdrawals",first);amount(w.get("feeAmount"),"0");amount(w.get("netAmount"),"10");eq(w.get("fundSourceLabel"),"直播服务净收入");
        denied(()->review(first,"pay"));review(first,"reject");amount(balance(f.host),"26.52");amount(income.balance(f.host).get("frozen"),"0");denied(()->review(first,"reject"));
        long next=withdraw(f.hostToken,"20");review(next,"approve");review(next,"pay");amount(balance(f.host),"6.52");amount(income.balance(f.host).get("frozen"),"0");denied(()->review(next,"pay"));denied(()->review(next,"reject"));
        eq(f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.host).get("balance"),ordinary);
        eq(((List<?>)income.summary(f.other).get("items")).size(),0);
        Map<String,Object> normal=withdrawal("10");normal.put("fundSource","balance");denied(()->f.run(()->f.app.withdraw(f.hostToken,normal)));
    }
    void concurrency()throws Exception {
        Map<String,Object> before=f.db.one("SELECT payload,revision,updated_by FROM auc_feature_config WHERE id=1");ExecutorService pool=Executors.newFixedThreadPool(2);
        try{f.run(()->{rates("10","10","10");adult();return null;});long product=id(f.run(()->gift("30.00")));long eid=id(f.apply(f.buyerToken,"gift",product,"30.00").get("id"));f.pay(eid,f.buyerToken);amount(balance(f.host),"27");
            CountDownLatch start=new CountDownLatch(1);Callable<Boolean> task=()->{start.await();try{withdraw(f.hostToken,"20");return true;}catch(com.ruoyi.common.exception.ServiceException expected){return false;}};
            Future<Boolean>a=pool.submit(task),b=pool.submit(task);start.countDown();require(a.get(15,TimeUnit.SECONDS)!=b.get(15,TimeUnit.SECONDS),"Exactly one withdrawal must succeed");amount(balance(f.host),"7");amount(income.balance(f.host).get("frozen"),"20");
            long wid=id(f.db.one("SELECT withdrawal_id FROM live_income_withdrawal WHERE user_id=? AND state='frozen'",f.host).get("withdrawal_id"));review(wid,"reject");amount(balance(f.host),"27");
        }finally{pool.shutdownNow();f.db.update("UPDATE auc_feature_config SET payload=?,revision=?,updated_by=? WHERE id=1",before.get("payload"),before.get("revision"),before.get("updated_by"));}
    }
}
