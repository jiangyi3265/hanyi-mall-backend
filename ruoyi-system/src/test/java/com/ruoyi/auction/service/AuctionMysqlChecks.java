package com.ruoyi.auction.service;

import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.pooled.PooledDataSource;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;
import static com.ruoyi.auction.service.TradeTermsChecks.*;

/** Opt-in local-only integration test. The fixed disposable port/database cannot target production. */
public final class AuctionMysqlChecks {
    private static final String DB = setting("QA_MYSQL_DB", "codex_auction_offset_qa");
    private static final String PORT = setting("QA_MYSQL_PORT", "33318");
    private static final String PASSWORD = setting("QA_MYSQL_PASSWORD", "");
    private static final String SERVER = "jdbc:mysql://127.0.0.1:" + PORT + "/";
    private static SqlSessionFactory factory;
    interface Work<T> { T run(AuctionMapper mapper, Connection connection) throws Exception; }
    static <T> T tx(Work<T> work) throws Exception {
        try (SqlSession s = factory.openSession(false)) {
            try { T result=work.run(s.getMapper(AuctionMapper.class),s.getConnection()); s.commit(); return result; }
            catch (Exception e) { s.rollback(); throw e; }
        }
    }
    static void sql(Connection c,String query,Object... values) throws Exception {
        try (PreparedStatement p=c.prepareStatement(query)) { for(int i=0;i<values.length;i++)p.setObject(i+1,values[i]);p.execute(); }
    }
    static Object scalar(Connection c,String query,Object... values) throws Exception {
        try (PreparedStatement p=c.prepareStatement(query)) { for(int i=0;i<values.length;i++)p.setObject(i+1,values[i]);try(ResultSet r=p.executeQuery()){if(!r.next())throw new AssertionError(query);return r.getObject(1);} }
    }
    static String setting(String name,String fallback){String value=System.getenv(name);return value==null||value.trim().isEmpty()?fallback:value.trim();}
    static void init() throws Exception {
        if(!DB.matches("(?i)[a-z0-9_]*(qa|test|acceptance)[a-z0-9_]*"))throw new IllegalArgumentException("QA_MYSQL_DB must name an isolated QA/test/acceptance database");
        if(!PORT.matches("\\d{2,5}"))throw new IllegalArgumentException("QA_MYSQL_PORT must be numeric");
        Class.forName("com.mysql.cj.jdbc.Driver");
        try(Connection c=DriverManager.getConnection(SERVER,"root",PASSWORD)) {
            sql(c,"CREATE DATABASE IF NOT EXISTS "+DB+" CHARACTER SET utf8mb4");
            money(scalar(c,"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=?",DB),"0");
        }
        String url=SERVER+DB+"?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai";
        try(Connection c=DriverManager.getConnection(url,"root",PASSWORD)) {
            String source=new String(Files.readAllBytes(Paths.get("sql/auction_business.sql")),StandardCharsets.UTF_8);
            Map<String,String> added=mapStrings();
            Matcher tables=Pattern.compile("(?ms)^CREATE TABLE IF NOT EXISTS (auc_\\w+) \\(.*?;\\s*$").matcher(source);
            int count=0;
            while(tables.find()) {
                String ddl=tables.group(),fields=added.get(tables.group(1));
                if(fields!=null)ddl=ddl.replaceAll("(?m)^  (?:"+fields+")\\b[^\\r\\n]*\\r?\\n","");
                sql(c,ddl);count++;
            }
            if(count<20)throw new AssertionError("Incomplete baseline schema");
            // Add each missing legacy column, then rerun to verify idempotence.
            for(int pass=0;pass<2;pass++)for(String name:Arrays.asList("20260903_goods_parameters.sql","20260903_trade_terms.sql","20260904_community_video.sql")) {
                ScriptRunner runner=new ScriptRunner(c);runner.setLogWriter(null);runner.setErrorLogWriter(null);runner.setStopOnError(true);
                try(Reader r=Files.newBufferedReader(Paths.get("sql",name),StandardCharsets.UTF_8)){runner.runScript(r);}
            }
            money(scalar(c,"SELECT COUNT(*) FROM auc_app_config WHERE config_key='auction.trade_rules'"),"1");
        }
        Configuration config=new Configuration(new Environment("local-qa",new JdbcTransactionFactory(),new PooledDataSource("com.mysql.cj.jdbc.Driver",url,"root",PASSWORD)));
        config.setLogImpl(org.apache.ibatis.logging.nologging.NoLoggingImpl.class);
        try(InputStream in=Files.newInputStream(Paths.get("ruoyi-system/src/main/resources/mapper/auction/AuctionMapper.xml"))) {
            new XMLMapperBuilder(in,config,"mapper/auction/AuctionMapper.xml",config.getSqlFragments()).parse();
        }
        factory=new SqlSessionFactoryBuilder().build(config);
        tx((m,c)->{
            sql(c,"INSERT INTO auc_user(user_id,phone,password_hash,nickname,balance) VALUES(99999,'qa-seller','not-a-login-hash','QA seller',0)");
            sql(c,"INSERT INTO auc_merchant(merchant_id,user_id,name,commission_rate,status) VALUES(1,99999,'QA merchant',10,'approved')");
            return null;
        });
    }
    static Map<String,String> mapStrings(){
        Map<String,String> m=new HashMap<>();
        m.put("auc_goods","weight_grams|art_category|trade_terms");
        m.put("auc_post","video_url");
        m.put("auc_order_item","size_text|weight_grams|art_category|goods_version|trade_terms|terms_confirmed");
        m.put("auc_auction","deposit_ratio|rule_snapshot");m.put("auc_order","auction_rules|payment_deadline");
        m.put("auc_deposit","accepted_rules|review_reason|reviewed_by|reviewed_at|forfeited_amount");return m;
    }
    static String token(long user){return "isolated-qa-"+user;}
    static void seed(long id,String shipping,String price) throws Exception {
        tx((m,c)->{
            long winner=id*10,loser=winner+1;
            for(long u:new long[]{winner,loser}){
                sql(c,"INSERT INTO auc_user(user_id,phone,password_hash,nickname,balance) VALUES(?,?,?, ?,10000)",u,"qa-"+u,"not-a-login-hash","QA only");
                sql(c,"INSERT INTO auc_user_token(user_id,token_hash,expires_at) VALUES(?,SHA2(?,256),DATE_ADD(NOW(),INTERVAL 1 DAY))",u,token(u));
                sql(c,"INSERT INTO auc_address(address_id,user_id,receiver_name,receiver_phone,province,city,district,detail) VALUES(?,?,'QA','000','北京市','市辖区','海淀区','isolated fixture')",u,u);
            }
            String terms=terms(shipping);
            sql(c,"INSERT INTO auc_goods(goods_id,merchant_id,title,cover_image,price,stock,status,audit_status,trade_terms) VALUES(?,1,'QA only','qa.png',1000,5,'on_sale','approved',?)",id,terms);
            Map<String,Object> policy=config("offset");policy.put("base","goods_price");policy.put("penaltyPercent","100");
            String rules=JSON.toJSONString(AuctionTradeRules.create(policy,"10",decimal("1000"),map("price","1000","tradeTerms",terms)));
            sql(c,"INSERT INTO auc_auction(auction_id,goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status,winner_user_id,rule_snapshot,deposit_ratio) VALUES(?,?,1,?,1,100,DATE_SUB(NOW(),INTERVAL 1 HOUR),DATE_ADD(NOW(),INTERVAL 1 DAY),'running',?,?,10)",id,id,price,winner,rules);
            return null;
        });
        for(long u:new long[]{id*10,id*10+1})tx((m,c)->service(AuctionAppService.class,m).payDeposit(token(u),id,map("accepted",true,"addressId",u,"freightAmount",shipping.equals("free")?"0":"12.50")));
    }
    static long settle(long id) throws Exception {
        return tx((m,c)->{
            sql(c,"UPDATE auc_auction SET end_time=DATE_SUB(NOW(),INTERVAL 1 MINUTE) WHERE auction_id=?",id);
            service(AuctionLifecycleService.class,m).advanceAuctions();
            return ((Number)scalar(c,"SELECT order_id FROM auc_order WHERE auction_id=?",id)).longValue();
        });
    }
    public static void main(String[] args) throws Exception {
        init();seed(1,"paid","1500");long order=settle(1);
        tx((m,c)->{money(m.lockOrder(order,10L).get("payAmount"),"1412.50");money(m.selectUserById(11L).get("balance"),"10000");money(m.selectUserById(10L).get("frozenBalance"),"100");return null;});
        // Simulate a late failure after the tail debit; the entire DB transaction must roll back.
        try {
            tx((m,c)->{
                AuctionMapper failing=(AuctionMapper)Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),new Class[]{AuctionMapper.class},(p,method,a)->{
                    if(method.getName().equals("deductFrozenBalance"))return 0;
                    try{return method.invoke(m,a);}catch(InvocationTargetException e){throw e.getCause();}
                });
                return service(AuctionAppService.class,failing).createPayment(token(10),order,map("channel","balance"));
            });throw new AssertionError("Expected rollback");
        }catch(ServiceException expected) { }
        tx((m,c)->{money(m.selectUserById(10L).get("balance"),"9900");equal(m.lockOrder(order,10L).get("status"),"pending_payment");money(scalar(c,"SELECT COUNT(*) FROM auc_payment"),"0");return null;});
        // Real row locks serialize concurrent payments: only one can consume the tail/deposit.
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);List<Future<Boolean>> attempts=new ArrayList<>();
        for(int i=0;i<2;i++)attempts.add(pool.submit(()->{start.await();try{tx((m,c)->service(AuctionAppService.class,m).createPayment(token(10),order,map("channel","balance")));return true;}catch(ServiceException duplicate){return false;}}));
        start.countDown();int successes=0;for(Future<Boolean> f:attempts)if(f.get(20,TimeUnit.SECONDS))successes++;pool.shutdownNow();equal(successes,1);
        tx((m,c)->{money(m.selectUserById(10L).get("balance"),"8487.50");money(m.selectUserById(10L).get("frozenBalance"),"0");equal(m.selectDeposit(1L,10L).get("status"),"applied");money(scalar(c,"SELECT COUNT(*) FROM auc_payment WHERE status='success'"),"1");money(m.selectDashboardStats().get("todayGmv"),"1512.50");m.selectDashboardTrend();return null;});
        // Failure after seller balance has been updated must roll back order, snapshot and balance.
        tx((m,c)->{sql(c,"UPDATE auc_order SET status='shipped' WHERE order_id=?",order);return null;});
        try {
            tx((m,c)->{
                AuctionMapper failing=(AuctionMapper)Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),new Class[]{AuctionMapper.class},(p,method,a)->{
                    if(method.getName().equals("insertWalletTx") && "merchant_settlement".equals(((Map<?,?>)a[0]).get("txType"))) throw new ServiceException("QA late ledger failure");
                    try{return method.invoke(m,a);}catch(InvocationTargetException e){throw e.getCause();}
                });
                service(AuctionAppService.class,failing).confirmReceipt(token(10),order);return null;
            });
            throw new AssertionError("Late settlement failure did not roll back");
        } catch(ServiceException expected){equal(expected.getMessage(),"QA late ledger failure");}
        tx((m,c)->{equal(m.lockOrder(order,10L).get("status"),"shipped");equal(m.lockOrderSettlement(order).get("status"),"pending");money(m.selectUserById(99999L).get("balance"),"0");money(scalar(c,"SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_type='merchant_settlement'"),"0");return null;});
        tx((m,c)->{service(AuctionAppService.class,m).confirmReceipt(token(10),order);money(m.selectUserById(99999L).get("balance"),"1332.50");equal(m.lockOrderSettlement(order).get("status"),"settled");money(scalar(c,"SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_type='merchant_settlement'"),"1");return null;});
        seed(2,"paid","1500");long overdue=settle(2);
        tx((m,c)->{sql(c,"UPDATE auc_order SET payment_deadline=DATE_SUB(NOW(),INTERVAL 1 MINUTE) WHERE order_id=?",overdue);service(AuctionLifecycleService.class,m).advanceOrders();equal(m.lockOrder(overdue,20L).get("status"),"cancelled");Map<String,Object>d=m.selectDeposit(2L,20L);equal(d.get("status"),"review");money(m.selectUserById(20L).get("frozenBalance"),"100");DepositSettlement.resolve(m,d,"forfeit_deposit","Isolated QA verified evidence","qa");money(m.selectUserById(20L).get("balance"),"9900");money(m.selectUserById(20L).get("frozenBalance"),"0");money(scalar(c,"SELECT forfeited_amount FROM auc_deposit WHERE auction_id=2 AND user_id=20"),"100");return null;});
        seed(3,"free","80");long covered=settle(3);
        tx((m,c)->{equal(m.lockOrder(covered,30L).get("status"),"pending_shipment");money(m.selectUserById(30L).get("balance"),"9920");money(m.selectUserById(30L).get("frozenBalance"),"0");money(m.selectDashboardStats().get("todayGmv"),"1592.50");return null;});
        tx((m,c)->{
            sql(c,"UPDATE auc_order SET status='shipped',shipped_at=DATE_SUB(NOW(),INTERVAL 11 DAY) WHERE order_id=?",covered);
            service(AuctionLifecycleService.class,m).advanceOrders();
            equal(m.lockOrderSettlement(covered).get("status"),"settled");money(m.selectUserById(99999L).get("balance"),"1402.90");
            service(AuctionLifecycleService.class,m).advanceOrders();money(m.selectUserById(99999L).get("balance"),"1402.90");
            money(scalar(c,"SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_type='merchant_settlement'"),"2");return null;
        });
        System.out.println("MYSQL PASS: migrations twice, real mapper, late ledger failure rolls back seller balance/order/settlement, exact commission, concurrent payment, tail+deposit accounting, loser refund, verified penalty, zero-tail automatic seller settlement and repeat-job safety. Local QA data only.");
    }
}
