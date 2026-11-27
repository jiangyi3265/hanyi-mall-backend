package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.lang.reflect.Constructor;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.mapper.*;
import com.ruoyi.auction.service.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Real MySQL/MyBatis reconciliation, with only the external provider transport replaced.
 * Adds isolated synthetic records. Never reads credentials, calls a provider or rewrites existing fixtures. */
public class RechargeReconciliationChecks extends LiveGiftWalletChecks {
    ShouqianbaMapper sqbMapper;
    ShouqianbaPaymentService service;
    final Map<String,ShouqianbaGateway.Trade> provider=new ConcurrentHashMap<>();
    long merchant;
    @Override void setup(String url)throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        DriverManagerDataSource source=new DriverManagerDataSource(url,"root","");source.setDriverClassName("com.mysql.cj.jdbc.Driver");
        db=new LiveStore(source);tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        SqlSessionFactoryBean factory=new SqlSessionFactoryBean();factory.setDataSource(source);
        factory.setMapperLocations(new ClassPathResource("mapper/auction/AuctionMapper.xml"),new ClassPathResource("mapper/auction/PayPalMapper.xml"),new ClassPathResource("mapper/auction/ShouqianbaMapper.xml"));
        SqlSessionTemplate session=new SqlSessionTemplate(factory.getObject());mapper=session.getMapper(AuctionMapper.class);sqbMapper=session.getMapper(ShouqianbaMapper.class);
        ShouqianbaConfiguration config=new ShouqianbaConfiguration(new StandardEnvironment()){
            @Override public boolean ready(){return true;}
            @Override public boolean credentialsReady(){return true;}
            @Override public boolean enabled(){return true;}
            @Override public String terminalSn(){return "testterminal";}
        };
        ShouqianbaOrderGuard guard=new ShouqianbaOrderGuard();set(guard,"mapper",sqbMapper);
        PayPalOrderGuard paypal=new PayPalOrderGuard();set(paypal,"mapper",session.getMapper(PayPalMapper.class));set(paypal,"sqb",guard);
        wallet=new LiveGiftWallet();wallet.db=db;wallet.orders=mapper;wallet.transactions=tx.getTransactionManager();wallet.sqbConfig=config;
        service=new ShouqianbaPaymentService();set(service,"orders",mapper);set(service,"payments",sqbMapper);set(service,"guard",guard);set(service,"paypal",paypal);set(service,"config",config);set(service,"transactionManager",tx.getTransactionManager());set(service,"creditWallet",wallet);
        set(service,"gateway",new ShouqianbaGateway(){
            @Override public String checkoutUrl(Map<String,Object> row){return "https://example.invalid/test-only";}
            @Override public Trade query(String no,String terminal){require("testterminal".equals(terminal),"Wrong test terminal");Trade t=provider.get(no);if(t==null)throw new AssertionError("Unexpected provider query");return t;}
            @Override public JSONObject verifyNotification(byte[] bytes,String ignored){return JSON.parseObject(new String(bytes,java.nio.charset.StandardCharsets.UTF_8));}
        });
        buyer=user("充值真实映射验收");merchant=PlatformShop.merchantId(mapper);
        require(merchant>0,"Local platform fixture required");
    }
    Map<String,Object> fixture(String amount,boolean batch){
        return run(()->{
            Map<String,Object>o=map("orderNo","CRSQL"+UUID.randomUUID().toString().replace("-",""),"userId",buyer,"merchantId",merchant,"orderType",LiveGiftWallet.ORDER_TYPE,"status","pending_payment","goodsAmount",new BigDecimal(amount),"freightAmount",BigDecimal.ZERO,"discountAmount",BigDecimal.ZERO,"payAmount",new BigDecimal(amount),"addressSnapshot","{}","buyerRemark","Isolated reconciliation check");
            mapper.insertOrder(o);
            if(batch)db.update("INSERT INTO auc_credit_recharge(user_id,request_key,order_id,amount,terms_version,rules_version,rules_snapshot) VALUES(?,?,?,?,?,?,?)",buyer,UUID.randomUUID().toString(),o.get("orderId"),new BigDecimal(amount),"test",LiveGiftWallet.RULES_VERSION,"test");
            return o;
        });
    }
    String attempt(Map<String,Object> o)throws Exception {
        String no=String.valueOf(service.create(buyer,id(o.get("orderId"))).get("paymentNo"));
        // Preserve the exact provider identifiers that the review transaction already learned.
        String sn=String.format("%016d",id(o.get("orderId")));
        db.update("UPDATE auc_sqb_payment SET provider_trade_no=?,channel_trade_no=?,payway='3' WHERE payment_no=?",sn,"WXTEST"+o.get("orderId"),no);
        provider.put(no,response(no,"PAID",new BigDecimal(o.get("payAmount").toString()).movePointRight(2).toBigIntegerExact().toString()));return no;
    }
    ShouqianbaGateway.Trade response(String no,String status,String cents)throws Exception {
        Map<String,Object> p=sqbMapper.find(no);JSONObject data=new JSONObject();data.put("client_sn",no);data.put("sn",p.get("providerTradeNo"));data.put("trade_no",p.get("channelTradeNo"));data.put("payway","3");data.put("total_amount",cents);data.put("net_amount",cents);data.put("order_status",status);
        Constructor<ShouqianbaGateway.Trade> c=ShouqianbaGateway.Trade.class.getDeclaredConstructor(JSONObject.class);c.setAccessible(true);return c.newInstance(data);
    }
    void notifyPaid(String no){JSONObject body=new JSONObject();ShouqianbaGateway.Trade t=provider.get(no);body.put("client_sn",no);body.put("sn",t.providerNo);body.put("total_amount",t.amount);service.notification(JSON.toJSONBytes(body),"synthetic-verification-only");}
    void reconcileChecks()throws Exception {
        Map<String,Object> o=fixture("10.00",true);long oid=id(o.get("orderId"));String no=attempt(o);
        Map<String,Object> mapped=mapper.selectOrder(oid,buyer),locked=run(()->mapper.lockOrder(oid,buyer));
        require(mapped.get("version") instanceof Number,"Actual order version is not numeric");
        require(locked.get("createdAt") instanceof Date,"Actual locked order date cannot be used for payment deadline");
        require(sqbMapper.find(no).get("payableUntil") instanceof Date,"Actual SQB Date mapping is wrong");
        System.out.println("Actual MyBatis types: selectOrder.payAmount="+mapped.get("payAmount").getClass().getSimpleName()+", version="+mapped.get("version").getClass().getSimpleName()+", lockOrder.createdAt="+locked.get("createdAt").getClass().getSimpleName()+", SQB.payableUntil="+sqbMapper.find(no).get("payableUntil").getClass().getSimpleName());
        db.update("UPDATE auc_sqb_payment SET status='review',last_error='original test review',last_checked_at=NULL,lease_until=NULL WHERE payment_no=?",no);
        service.reconcile(no);eq(sqbMapper.find(no).get("status"),"review");eq(mapper.selectOrder(oid,buyer).get("status"),"pending_payment");eq(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=?",oid),0);moneyEq(credit(buyer),"0");
        // Same narrow operator recovery as production: no order/batch/account/amount changes.
        run(()->{mapper.lockOrder(oid,buyer);Map<String,Object>p=sqbMapper.lock(no);eq(p.get("status"),"review");eq(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=?",oid),0);db.update("UPDATE auc_sqb_payment SET status='pending',last_checked_at=NULL,lease_until=NULL WHERE payment_no=? AND status='review'",no);return null;});
        service.reconcile(no);
        eq(sqbMapper.find(no).get("status"),"completed");eq(mapper.selectOrder(oid,buyer).get("status"),"completed");eq(mapper.selectOrder(oid,buyer).get("version"),2);
        eq(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=? AND status='success' AND channel='shouqianba'",oid),1);eq(db.count("SELECT COUNT(*) FROM auc_credit_tx WHERE tx_no=?","CREDIT_"+oid),1);moneyEq(credit(buyer),"10");moneyEq(mapper.selectUserById(buyer).get("balance"),"10000");
        Map<String,Object>batch=db.one("SELECT * FROM auc_credit_recharge WHERE order_id=?",oid);eq(batch.get("status"),"credited");eq(batch.get("payment_no"),no);moneyEq(batch.get("remaining_amount"),"10");eq(db.count("SELECT COUNT(*) FROM auc_order_settlement WHERE order_id=?",oid),0);
        // Two callback transactions serialize through actual order/payment locks; no mocked mapper.
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch go=new CountDownLatch(1);
        try{List<Future<?>>jobs=new ArrayList<>();for(int i=0;i<2;i++)jobs.add(pool.submit(()->{go.await();notifyPaid(no);return null;}));go.countDown();for(Future<?>job:jobs)job.get(15,TimeUnit.SECONDS);}finally{pool.shutdownNow();}
        db.update("UPDATE auc_sqb_payment SET last_checked_at=NULL WHERE payment_no=?",no);service.reconcile(no);
        eq(db.count("SELECT COUNT(*) FROM auc_credit_tx WHERE tx_no=?","CREDIT_"+oid),1);moneyEq(credit(buyer),"10");
        // A missing batch must roll back payment success and order changes together.
        Map<String,Object> missing=fixture("3.00",false);String missingNo=attempt(missing);service.reconcile(missingNo);
        eq(sqbMapper.find(missingNo).get("status"),"pending");eq(mapper.selectOrder(id(missing.get("orderId")),buyer).get("status"),"pending_payment");eq(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=?",missing.get("orderId")),0);moneyEq(credit(buyer),"10");
        Map<String,Object> cancelled=fixture("4.00",true);String cancelledNo=attempt(cancelled);db.update("UPDATE auc_order SET status='cancelled',version=version+1,cancelled_at=NOW() WHERE order_id=?",cancelled.get("orderId"));service.reconcile(cancelledNo);
        eq(sqbMapper.find(cancelledNo).get("status"),"review");eq(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=?",cancelled.get("orderId")),0);moneyEq(credit(buyer),"10");
    }
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Only isolated loopback hanyi_live_test permitted");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        RechargeReconciliationChecks t=new RechargeReconciliationChecks();t.setup(args[0]);t.reconcileChecks();
        System.out.println("PASS real MySQL + production MyBatis: review does not credit; exact original pending recovery independently reconciles PAID into one ledger/order/batch/account commit; duplicate concurrent callbacks and polling credit once; missing batch rolls back all writes; cancelled late payment stays review. No provider calls, no production writes.");
    }
}
