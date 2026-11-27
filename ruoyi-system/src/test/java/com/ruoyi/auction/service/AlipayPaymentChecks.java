package com.ruoyi.auction.service;

import java.lang.reflect.*;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.springframework.transaction.*;
import org.springframework.transaction.support.SimpleTransactionStatus;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.*;
import com.ruoyi.common.exception.ServiceException;

/** Offline protocol/accounting checks. Ephemeral test keys; no network or production data. */
public final class AlipayPaymentChecks {
    private static final String TRADE="2026101522001400000000000001";
    private static Map<String,String> settings;
    private static KeyPair merchantKey, providerKey;
    private static void check(boolean value,String message) { if(!value) throw new AssertionError(message); }
    private static void set(Object o,String key,Object value) throws Exception { Field f=o.getClass().getDeclaredField(key);f.setAccessible(true);f.set(o,value); }
    private static Map<String,Object> map(Object... args) { Map<String,Object> m=new HashMap<>();for(int i=0;i<args.length;i+=2)m.put(args[i].toString(),args[i+1]);return m; }
    private static Map<String,Object> copy(Map<String,Object> m) { return m==null?null:new HashMap<>(m); }
    private static void rejected(Runnable call) { try { call.run();throw new AssertionError("Unsafe operation accepted"); } catch(ServiceException expected) { } }
    private static String content(Map<String,String> fields) { StringJoiner out=new StringJoiner("&");new TreeMap<>(fields).forEach((k,v)->{if(v!=null&&!v.isEmpty())out.add(k+"="+v);});return out.toString(); }
    private static Map<String,String> signed(Map<String,String> fields) throws Exception {
        Map<String,String> out=new HashMap<>(fields);out.remove("sign");out.remove("sign_type");
        Signature signer=Signature.getInstance("SHA256withRSA");signer.initSign(providerKey.getPrivate());signer.update(content(out).getBytes(StandardCharsets.UTF_8));
        out.put("sign",Base64.getEncoder().encodeToString(signer.sign()));out.put("sign_type","RSA2");return out;
    }
    private static Map<String,String> notification(String no,String status) throws Exception {
        Map<String,String> m=new HashMap<>();m.put("out_trade_no",no);m.put("trade_no",TRADE);m.put("total_amount","9.50");m.put("app_id",settings.get("ALIPAY_APP_ID"));m.put("seller_id",settings.get("ALIPAY_SELLER_ID"));m.put("trade_status",status);return signed(m);
    }
    private static class FakeGateway extends AlipayGateway {
        Trade answer=Trade.missing(); boolean broken; int queries;
        @Override public Trade query(String no) { queries++;if(broken)throw new ServiceException("offline timeout");return answer; }
        @Override public boolean close(String no) { return "TRADE_CLOSED".equals(answer.status); }
    }
    private static class Fixture implements PlatformTransactionManager {
        final ReentrantLock mutex=new ReentrantLock();
        Map<String,Object> order=map("orderId",1L,"orderNo","O-OFFLINE-1","userId",2L,"merchantId",7L,"orderType","normal","status","pending_payment","payAmount",new BigDecimal("9.50"),"createdAt",new Date(),"version",0);
        Map<String,Map<String,Object>> rows=new LinkedHashMap<>(),ledger=new HashMap<>();
        Map<String,Object> otherPayment; boolean failOrderUpdate; int updates, inserts;
        final FakeGateway gateway=new FakeGateway(); final AlipayPaymentService service=new AlipayPaymentService();
        final AlipayOrderGuard guard=new AlipayOrderGuard(); final PayPalOrderGuard paypal=new PayPalOrderGuard();
        final AlipayConfiguration config=new AlipayConfiguration(settings::get);
        Fixture() throws Exception {
            AuctionMapper orders=(AuctionMapper)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{AuctionMapper.class},(p,m,a)->{
                switch(m.getName()) {
                    case "selectPlatformShop": return map("merchantId",7L);
                    case "selectOrder":case "lockOrder": return Objects.equals(a[0],1L)&&Objects.equals(a[1],2L)?copy(order):null;
                    case "selectPaymentByNo":return copy(ledger.get(a[0]));
                    case "insertPayment": { Map<String,Object> l=copy((Map<String,Object>)a[0]);check(!ledger.containsKey(l.get("paymentNo")),"duplicate ledger");ledger.put((String)l.get("paymentNo"),l);inserts++;return 1; }
                    case "markPaymentSuccess": { Map<String,Object> l=ledger.get(a[0]);if(l==null||!"pending".equals(l.get("status")))return 0;l.put("status","success");return 1; }
                    case "updateOrderStatus":if(failOrderUpdate)return 0;check(Objects.equals(order.get("status"),a[1]),"unexpected order transition");order.put("status",a[2]);order.put("version",(int)order.get("version")+1);updates++;return 1;
                    default: throw new AssertionError("Unexpected order mapper call "+m.getName());
                }
            });
            AlipayMapper payments=(AlipayMapper)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{AlipayMapper.class},(p,m,a)->{
                switch(m.getName()) {
                    case "storageTables":return 1;
                    case "find":case "lock":return copy(rows.get(a[0]));
                    case "active":return rows.values().stream().filter(r->Objects.equals(r.get("activeOrderId"),a[0])).map(AlipayPaymentChecks::copy).findFirst().orElse(null);
                    case "risk":return rows.values().stream().filter(r->Objects.equals(r.get("orderId"),a[0])&&"review".equals(r.get("status"))).map(AlipayPaymentChecks::copy).findFirst().orElse(null);
                    case "insert":case "update": { Map<String,Object> r=copy((Map<String,Object>)a[0]);rows.put((String)r.get("paymentNo"),r);return 1; }
                    case "list":case "due":return new ArrayList<>(rows.values());
                    default: throw new AssertionError("Unexpected payment mapper call "+m.getName());
                }
            });
            PayPalMapper pp=(PayPalMapper)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{PayPalMapper.class},(p,m,a)->m.getName().equals("storageTables")?2:m.getName().equals("active")?otherPayment:null);
            set(guard,"mapper",payments);set(paypal,"mapper",pp);set(paypal,"alipay",guard);
            Field field=AlipayGateway.class.getDeclaredField("config");field.setAccessible(true);field.set(gateway,config);
            set(service,"orders",orders);set(service,"payments",payments);set(service,"guard",guard);set(service,"paypal",paypal);set(service,"config",config);set(service,"gateway",gateway);set(service,"transactionManager",this);
        }
        @Override public TransactionStatus getTransaction(TransactionDefinition d) { mutex.lock();return new Snapshot(); }
        class Snapshot extends SimpleTransactionStatus {
            final Map<String,Object> oldOrder=copy(order);
            final Map<String,Map<String,Object>> oldRows=deep(rows),oldLedger=deep(ledger);
            final int oldUpdates=updates,oldInserts=inserts;
        }
        private Map<String,Map<String,Object>> deep(Map<String,Map<String,Object>> m) { Map<String,Map<String,Object>> n=new LinkedHashMap<>();m.forEach((k,v)->n.put(k,copy(v)));return n; }
        @Override public void commit(TransactionStatus s) { mutex.unlock(); }
        @Override public void rollback(TransactionStatus status) { Snapshot s=(Snapshot)status;order=s.oldOrder;rows=s.oldRows;ledger=s.oldLedger;updates=s.oldUpdates;inserts=s.oldInserts;mutex.unlock(); }
        String create() { return (String)service.create(2L,1L).get("paymentNo"); }
        void unthrottle(String no) { rows.get(no).put("lastCheckedAt",new Date(0)); }
    }
    public static void main(String[] args) throws Exception {
        KeyPairGenerator keys=KeyPairGenerator.getInstance("RSA");keys.initialize(2048);merchantKey=keys.generateKeyPair();providerKey=keys.generateKeyPair();
        Path dir=Files.createTempDirectory("alipay-offline-");Path priv=dir.resolve("private.pem"),pub=dir.resolve("provider.pem");
        try {
            Files.write(priv,Base64.getEncoder().encode(merchantKey.getPrivate().getEncoded()));Files.write(pub,Base64.getEncoder().encode(providerKey.getPublic().getEncoded()));
            settings=new HashMap<>();settings.put("ALIPAY_APP_ID","2026000000000001");settings.put("ALIPAY_SELLER_ID","2088000000000001");settings.put("ALIPAY_ENVIRONMENT","sandbox");settings.put("ALIPAY_ENABLED","true");settings.put("ALIPAY_PRIVATE_KEY_FILE",priv.toString());settings.put("ALIPAY_PUBLIC_KEY_FILE",pub.toString());settings.put("ALIPAY_SITE_ORIGIN","https://www.hanyipaimai.com");settings.put("ALIPAY_NOTIFY_URL","https://www.hanyipaimai.com/prod-api/app/alipay/notify");
            Fixture f=new Fixture();check(f.config.ready(),"fixture config ready");
            settings.put("ALIPAY_ENABLED","false");check(!f.service.ready(),"disabled stays closed");rejected(()->f.service.create(2L,1L));settings.put("ALIPAY_ENABLED","true");
            settings.put("ALIPAY_NOTIFY_URL","https://evil.example/app/alipay/notify");check(!f.config.ready(),"reject external callback");settings.put("ALIPAY_NOTIFY_URL","https://www.hanyipaimai.com/prod-api/app/alipay/notify");
            String no=f.create();check(no.equals(f.create())&&f.rows.size()==1,"retries reuse payment");
            check(f.paypal.blocksPayment(1L),"blocks auto expiry");rejected(()->f.paypal.requireNoPendingPayment(1L));rejected(()->f.paypal.requireNoAlipayPayment(1L));rejected(()->f.paypal.requireFulfillmentAllowed(1L));
            rejected(()->f.service.status(999L,1L,no));rejected(()->f.service.create(999L,1L));
            String url=f.gateway.checkoutUrl(f.rows.get(no));Map<String,String> qp=new HashMap<>();for(String kv:URI.create(url).getRawQuery().split("&")){String[] pair=kv.split("=",2);qp.put(URLDecoder.decode(pair[0],"UTF-8"),URLDecoder.decode(pair[1],"UTF-8"));}
            String sign=qp.remove("sign");Signature verifier=Signature.getInstance("SHA256withRSA");verifier.initVerify(merchantKey.getPublic());verifier.update(content(qp).getBytes(StandardCharsets.UTF_8));check(verifier.verify(Base64.getDecoder().decode(sign)),"real SDK URL RSA2 signature");
            Map<String,Object> biz=JSON.parseObject(qp.get("biz_content"));check("9.50".equals(biz.get("total_amount")),"server amount preserved");check(settings.get("ALIPAY_SELLER_ID").equals(biz.get("seller_id")),"seller fixed");check(biz.containsKey("time_expire"),"absolute expiry signed");check(qp.get("notify_url").equals(settings.get("ALIPAY_NOTIFY_URL")),"notify address signed");
            Map<String,String> good=notification(no,"TRADE_SUCCESS"),tampered=new HashMap<>(good);tampered.put("total_amount","0.01");rejected(()->f.service.notification(tampered));
            for(String key:Arrays.asList("total_amount","app_id","seller_id","trade_no")) { Map<String,String> changed=new HashMap<>(good);changed.put(key,key.equals("total_amount")?"0.01":"0000");Map<String,String> validWrong=signed(changed);rejected(()->f.service.notification(validWrong)); }
            check(f.inserts==0&&"pending_payment".equals(f.order.get("status")),"bad notifications never mark paid");
            f.failOrderUpdate=true;rejected(()->f.service.notification(good));check(f.ledger.isEmpty()&&"pending".equals(f.rows.get(no).get("status")),"transaction rollback includes ledger");f.failOrderUpdate=false;
            ExecutorService pool=Executors.newFixedThreadPool(4);try { List<Future<?>> calls=new ArrayList<>();for(int i=0;i<12;i++)calls.add(pool.submit(()->f.service.notification(good)));for(Future<?> call:calls)call.get(); } finally {pool.shutdownNow();}
            check(f.updates==1&&f.inserts==1&&"pending_shipment".equals(f.order.get("status")),"parallel duplicate callbacks single accounting");f.paypal.requireFulfillmentAllowed(1L);
            f.service.notification(notification(no,"WAIT_BUYER_PAY"));check("completed".equals(f.rows.get(no).get("status")),"old wait does not regress paid");
            Map<String,String> refunded=new HashMap<>(good);refunded.put("refund_fee","1.00");f.service.notification(signed(refunded));check("review".equals(f.rows.get(no).get("status")),"refund held for review");rejected(()->f.paypal.requireFulfillmentAllowed(1L));
            Fixture query=new Fixture();String q=query.create();query.gateway.answer=new AlipayGateway.Trade(q,TRADE,"TRADE_SUCCESS","9.50");check(Boolean.TRUE.equals(query.service.status(2L,1L,q).get("paid")),"query recovers missed notification");check(query.inserts==1,"query accounting once");
            Fixture pending=new Fixture();String p=pending.create();check("pending".equals(pending.service.status(2L,1L,p).get("status")),"not found cannot release reusable signed URL");pending.gateway.broken=true;pending.unthrottle(p);check("pending".equals(pending.service.status(2L,1L,p).get("status")),"network failure retains lock");pending.gateway.broken=false;pending.unthrottle(p);pending.rows.get(p).put("payableUntil",new Date(System.currentTimeMillis()-180000));check("closed".equals(pending.service.status(2L,1L,p).get("status")),"expired absent trade closes safely");pending.paypal.requireNoPendingPayment(1L);
            pending.service.notification(notification(p,"TRADE_SUCCESS"));check("review".equals(pending.rows.get(p).get("status"))&&pending.inserts==0,"late money after close is held");rejected(()->pending.paypal.requireNoPendingPayment(1L));
            Fixture closed=new Fixture();String c=closed.create();closed.gateway.answer=new AlipayGateway.Trade(c,TRADE,"TRADE_CLOSED","9.50");check("closed".equals(closed.service.close(2L,1L,c).get("status")),"verified remote close releases channel");closed.paypal.requireNoPendingPayment(1L);
            Fixture clash=new Fixture();clash.otherPayment=map("status","created");rejected(()->clash.create());check(clash.rows.isEmpty(),"PayPal active prevents Alipay start");
            Fixture scope=new Fixture();scope.order.put("merchantId",8L);rejected(()->scope.create());scope.order.put("merchantId",7L);scope.order.put("orderType","auction");rejected(()->scope.create());
            Configuration mybatis=new Configuration();try(java.io.InputStream in=AlipayPaymentChecks.class.getResourceAsStream("/mapper/auction/AlipayMapper.xml")){new XMLMapperBuilder(in,mybatis,"AlipayMapper.xml",mybatis.getSqlFragments()).parse();}check(mybatis.hasStatement("com.ruoyi.auction.mapper.AlipayMapper.due"),"mapper XML parsed");
            System.out.println("PASS Alipay: real RSA2 signatures, tampering, ownership/scope, rollback, parallel duplicate notifications, missed-notification query, timeout safety, refund holds, cross-channel locks, mapper XML. OFFLINE ONLY.");
        } finally {Files.deleteIfExists(priv);Files.deleteIfExists(pub);Files.deleteIfExists(dir);}
    }
}
