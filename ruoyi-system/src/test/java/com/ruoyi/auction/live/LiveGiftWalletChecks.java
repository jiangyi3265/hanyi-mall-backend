package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.core.env.StandardEnvironment;
import com.ruoyi.auction.service.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Real local MySQL transactions only. Synthetic provider ledgers; never contacts a payment API. */
public class LiveGiftWalletChecks extends LiveFlowChecks {
    LiveGiftWallet wallet;
    public static void main(String[]args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated local test database required");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveGiftWalletChecks t=new LiveGiftWalletChecks();t.setup(args[0]);t.prepare();t.checks();
        System.out.println("PASS consumption credit: separate non-withdrawable ledger, consent/adult/amount validation, repeated request/verified credit, rollback on mismatch, FIFO spending, duplicate payments, batch restoration, partial refund reservations, exact-once completion, and concurrent spend/refund protection; no payment provider calls");
    }
    void prepare()throws Exception {
        wallet=new LiveGiftWallet();wallet.db=db;wallet.orders=mapper;wallet.transactions=tx.getTransactionManager();
        wallet.sqbConfig=new ShouqianbaConfiguration(new StandardEnvironment()){@Override public boolean ready(){return true;}@Override public boolean credentialsReady(){return true;}};
        wallet.agreements=new LiveAgreements(){@Override public void accept(long uid,String context,Object version,boolean accepted){require(accepted&&"credit-test-terms".equals(version),"Test agreement mismatch");}};
        set(app,"creditWallet",wallet);commerce.creditWallet=wallet;
    }
    Map<String,Object> body(String amount){return map("amount",amount,"requestKey",UUID.randomUUID().toString(),"roomId",room,"accepted",true,"termsVersion","credit-test-terms","rulesVersion",LiveGiftWallet.RULES_VERSION);}
    void adult(long uid){run(()->{live.verify(uid,map("status","approved","reference","test-credit","adult",true),"test");return null;});}
    Map<String,Object> recharge(long uid,String amount){return run(()->wallet.create(uid,body(amount)));}
    String receive(long uid,Map<String,Object> recharge,String override){
        return run(()->{long oid=id(recharge.get("orderId"));Map<String,Object>o=mapper.lockOrder(oid,uid);
            String no="SQ"+UUID.randomUUID().toString().replace("-","").substring(0,30);
            String providerNo=String.format("%016d",oid);
            BigDecimal paid=new BigDecimal(override==null?String.valueOf(o.get("payAmount")):override);
            mapper.insertPayment(map("paymentNo",no,"orderId",oid,"userId",uid,"channel","shouqianba","amount",paid,"status","pending"));
            mapper.markPaymentSuccess(no,providerNo,"synthetic verified payment");
            mapper.updateOrderStatus(oid,"pending_payment","pending_shipment","paid_at",((Number)o.get("version")).intValue());
            db.update("INSERT INTO auc_sqb_payment(payment_no,order_id,order_no,user_id,merchant_id,environment,expected_terminal_sn,amount,status,active_order_id,provider_trade_no,payable_until,paid_at) VALUES(?,?,?,?,?,'live','test-terminal',?,'completed',?,?,DATE_ADD(NOW(),INTERVAL 1 DAY),NOW())",no,oid,o.get("orderNo"),uid,o.get("merchantId"),paid,oid,providerNo);
            wallet.creditConfirmed(o,no);wallet.creditConfirmed(o,no);return no;
        });
    }
    long order(long uid,String amount,String type){return run(()->{Map<String,Object>o=map("orderNo","CWTEST"+UUID.randomUUID().toString().replace("-",""),"userId",uid,"merchantId",PlatformShop.merchantId(mapper),"orderType",type,"status","pending_payment","goodsAmount",new BigDecimal(amount),"freightAmount",BigDecimal.ZERO,"discountAmount",BigDecimal.ZERO,"payAmount",new BigDecimal(amount),"addressSnapshot","{}","buyerRemark","test");mapper.insertOrder(o);return id(o.get("orderId"));});}
    BigDecimal credit(long uid){return new BigDecimal(wallet.read(uid).get("balance").toString());}
    ShouqianbaGateway.Trade trade(String no,String amount,String net,String state)throws Exception {
        com.alibaba.fastjson2.JSONObject data=new com.alibaba.fastjson2.JSONObject();data.put("client_sn",no);data.put("sn",db.one("SELECT provider_trade_no FROM auc_sqb_payment WHERE payment_no=?",no).get("provider_trade_no"));data.put("total_amount",amount);data.put("net_amount",net);data.put("order_status",state);
        java.lang.reflect.Constructor<ShouqianbaGateway.Trade> constructor=ShouqianbaGateway.Trade.class.getDeclaredConstructor(com.alibaba.fastjson2.JSONObject.class);constructor.setAccessible(true);return constructor.newInstance(data);
    }
    void moneyEq(Object actual,String expected){if(new BigDecimal(actual.toString()).compareTo(new BigDecimal(expected))!=0)throw new AssertionError(actual+" != "+expected);}
    void payCredit(long oid,String token){run(()->app.createPayment(token,oid,map("channel",LiveGiftWallet.CHANNEL)));}
    void checks()throws Exception {
        denied(()->recharge(buyer,"10.00"));adult(buyer);adult(other);
        for(String value:Arrays.asList("0","-1","5000.01","0.001","NaN"))denied(()->recharge(buyer,value));
        Map<String,Object> bad=body("20");bad.put("accepted",false);denied(()->run(()->wallet.create(buyer,bad)));
        Map<String,Object>expiredRequest=body("1");Map<String,Object>expired=run(()->wallet.create(buyer,expiredRequest));db.update("UPDATE auc_order SET status='cancelled' WHERE order_id=?",expired.get("orderId"));eq(run(()->wallet.create(buyer,expiredRequest)).get("status"),"cancelled");
        Map<String,Object> request=body("20.00");Map<String,Object>r=run(()->wallet.create(buyer,request));
        eq(run(()->wallet.create(buyer,request)).get("orderId"),r.get("orderId"));
        request.put("amount","21");denied(()->run(()->wallet.create(buyer,request)));
        long oid=id(r.get("orderId"));eq(db.count("SELECT COUNT(*) FROM auc_order_settlement WHERE order_id=?",oid),0);
        denied(()->app.pageData("pages/product/order_detail",oid,null,null,null,null,null,null,false,null,otherToken));
        require(app.pageData("unknown/order_detail",oid,null,null,null,null,null,null,false,null,null).isEmpty(),"Unauthenticated unknown routes must not expose an order");
        denied(()->run(()->app.createPayment(buyerToken,oid,map("channel","balance"))));
        denied(()->receive(buyer,r,"19.99"));eq(mapper.selectOrder(oid,buyer).get("status"),"pending_payment");moneyEq(credit(buyer),"0");
        String no=receive(buyer,r,null);moneyEq(credit(buyer),"20");eq(mapper.selectOrder(oid,buyer).get("status"),"completed");
        eq(db.count("SELECT COUNT(*) FROM auc_credit_tx WHERE tx_no=?","CREDIT_"+oid),1);moneyEq(mapper.selectUserById(buyer).get("balance"),"10000");
        long first=order(buyer,"6.00","normal");payCredit(first,buyerToken);moneyEq(credit(buyer),"14");denied(()->payCredit(first,buyerToken));
        eq(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=? AND status='success'",first),1);moneyEq(mapper.selectUserById(buyer).get("balance"),"10000");
        long deposit=order(buyer,"1.00","live_deposit");denied(()->payCredit(deposit,buyerToken));moneyEq(credit(buyer),"14");
        Map<String,Object>rfbody=map("amount","4.00","requestKey",UUID.randomUUID().toString());long rid=id(r.get("id"));
        Map<String,Object>refund=run(()->wallet.requestRefund(buyer,rid,rfbody));eq(run(()->wallet.requestRefund(buyer,rid,rfbody)).get("id"),refund.get("id"));moneyEq(credit(buyer),"10");
        denied(()->run(()->wallet.requestRefund(other,rid,map("amount","1","requestKey",UUID.randomUUID().toString()))));
        denied(()->run(()->wallet.requestRefund(buyer,rid,map("amount","11","requestKey",UUID.randomUUID().toString()))));
        eq(wallet.ownsRefund(no,"2000","1600"),true);eq(wallet.ownsRefund(no,"2000","1800"),false);eq(wallet.ownsRefund(no,"2000","1500"),false);
        ShouqianbaGateway.Trade confirmed=trade(no,"2000","1600","PARTIAL_REFUNDED");
        run(()->{wallet.confirmProviderRefund(id(refund.get("id")),confirmed);wallet.confirmProviderRefund(id(refund.get("id")),confirmed);wallet.freezeRefund(id(refund.get("id")));return null;});moneyEq(credit(buyer),"10");eq(db.one("SELECT status FROM auc_sqb_payment WHERE payment_no=?",no).get("status"),"completed");
        moneyEq(db.one("SELECT refunded_amount FROM auc_credit_recharge WHERE id=?",rid).get("refunded_amount"),"4");
        run(()->{mapper.lockOrder(first,buyer);wallet.restore(first,buyer,new BigDecimal("6.00"),"test refund");wallet.restore(first,buyer,new BigDecimal("6.00"),"duplicate");return null;});moneyEq(credit(buyer),"16");moneyEq(mapper.selectUserById(buyer).get("balance"),"10000");
        Map<String,Object>secondBatch=recharge(buyer,"10");receive(buyer,secondBatch,null);long split=order(buyer,"20.00","normal");payCredit(split,buyerToken);eq(db.count("SELECT COUNT(*) FROM auc_credit_allocation WHERE order_id=?",split),2);moneyEq(credit(buyer),"6");
        run(()->{mapper.lockOrder(split,buyer);wallet.restore(split,buyer,new BigDecimal("20"),"restore FIFO");return null;});moneyEq(credit(buyer),"26");
        // Two different order rows still serialize through the same independent account.
        Map<String,Object>otherRecharge=recharge(other,"10");receive(other,otherRecharge,null);
        long a=order(other,"7","normal"),b=order(other,"7","normal");
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);
        try {List<Future<Boolean>> jobs=new ArrayList<>();for(long id:new long[]{a,b})jobs.add(pool.submit(()->{start.await();try{payCredit(id,otherToken);return true;}catch(com.ruoyi.common.exception.ServiceException rejected){return false;}}));start.countDown();int ok=0;for(Future<Boolean>j:jobs)if(j.get(15,TimeUnit.SECONDS))ok++;eq(ok,1);moneyEq(credit(other),"3");}finally{pool.shutdownNow();}
        long raceOrder=order(buyer,"20","normal");long secondId=id(secondBatch.get("id"));ExecutorService race=Executors.newFixedThreadPool(2);CountDownLatch go=new CountDownLatch(1);
        try {Future<Boolean>spend=race.submit(()->{go.await();try{payCredit(raceOrder,buyerToken);return true;}catch(com.ruoyi.common.exception.ServiceException rejected){return false;}});
            Future<Boolean>returning=race.submit(()->{go.await();try{run(()->wallet.requestRefund(buyer,secondId,map("amount","10","requestKey",UUID.randomUUID().toString())));return true;}catch(com.ruoyi.common.exception.ServiceException rejected){return false;}});go.countDown();boolean paid=spend.get(15,TimeUnit.SECONDS),reserved=returning.get(15,TimeUnit.SECONDS);require(!(paid&&reserved),"Concurrent spend and refund overspent the account");require(paid||reserved,"Neither operation completed");moneyEq(credit(buyer),paid?"6":"16");}finally{race.shutdownNow();}
        moneyEq(db.one("SELECT COALESCE(SUM(remaining_amount),0) amount FROM auc_credit_recharge WHERE user_id=?",buyer).get("amount"),credit(buyer).toString());
        moneyEq(mapper.selectUserById(buyer).get("balance"),"10000");
        Map<String,Object>reviewBatch=recharge(other,"10");String reviewNo=receive(other,reviewBatch,null);long reviewId=id(reviewBatch.get("id"));
        Map<String,Object>reviewRefund=run(()->wallet.requestRefund(other,reviewId,map("amount","2","requestKey",UUID.randomUUID().toString())));
        ShouqianbaGateway.Trade extraDashboardRefund=trade(reviewNo,"1000","700","PARTIAL_REFUNDED");
        run(()->{wallet.confirmProviderRefund(id(reviewRefund.get("id")),extraDashboardRefund);return null;});
        eq(db.one("SELECT status FROM auc_credit_refund WHERE id=?",reviewRefund.get("id")).get("status"),"pending");
        eq(db.one("SELECT status FROM auc_sqb_payment WHERE payment_no=?",reviewNo).get("status"),"review");
        moneyEq(wallet.read(other).get("frozenBalance"),"8");moneyEq(credit(other),"3");
        long blocked=order(other,"4","normal");denied(()->payCredit(blocked,otherToken));moneyEq(wallet.read(other).get("totalBalance"),"11");
        Map<String,Object>preflightBatch=recharge(other,"5");String preflightNo=receive(other,preflightBatch,null);
        Map<String,Object>preflightRefund=run(()->wallet.requestRefund(other,id(preflightBatch.get("id")),map("amount","1","requestKey",UUID.randomUUID().toString())));
        run(()->{wallet.freezeRefund(id(preflightRefund.get("id")));wallet.freezeRefund(id(preflightRefund.get("id")));return null;});
        eq(db.one("SELECT status FROM auc_sqb_payment WHERE payment_no=?",preflightNo).get("status"),"review");moneyEq(wallet.read(other).get("frozenBalance"),"12");moneyEq(credit(other),"3");
        // Create an old REPEATABLE READ snapshot, then freeze the funding source
        // before that transaction tries to spend. It must use the current hold.
        long heldUser=user("充值冻结并发测试");String heldToken=token(heldUser);adult(heldUser);
        Map<String,Object>heldBatch=recharge(heldUser,"10");receive(heldUser,heldBatch,null);
        Map<String,Object>heldRefund=run(()->wallet.requestRefund(heldUser,id(heldBatch.get("id")),map("amount","2","requestKey",UUID.randomUUID().toString())));
        long heldOrder=order(heldUser,"1","normal");CountDownLatch snapshotReady=new CountDownLatch(1),held=new CountDownLatch(1);ExecutorService holding=Executors.newSingleThreadExecutor();
        try {Future<Boolean>stale=holding.submit(()->{try{return run(()->{mapper.selectUserById(heldUser);snapshotReady.countDown();try{if(!held.await(10,TimeUnit.SECONDS))throw new AssertionError("Freeze latch timed out");}catch(InterruptedException e){throw new RuntimeException(e);}app.createPayment(heldToken,heldOrder,map("channel",LiveGiftWallet.CHANNEL));return true;});}catch(com.ruoyi.common.exception.ServiceException denied){return false;}});
            require(snapshotReady.await(10,TimeUnit.SECONDS),"Old snapshot not established");run(()->{wallet.freezeRefund(id(heldRefund.get("id")));return null;});held.countDown();eq(stale.get(15,TimeUnit.SECONDS),false);moneyEq(credit(heldUser),"0");moneyEq(wallet.read(heldUser).get("frozenBalance"),"8");
        }finally{held.countDown();holding.shutdownNow();}
    }
}
