package com.ruoyi.auction.service;
import java.lang.reflect.*;
import java.math.BigDecimal;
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
import com.alibaba.fastjson2.*;
import com.ruoyi.auction.mapper.*;
import com.ruoyi.common.exception.ServiceException;
/** Offline real-signature and transaction-boundary checks; no production calls. */
public final class ShouqianbaPaymentChecks {
    private static final String TRADE="7895259867120667", TERMINAL="TEST6015";
    private static Map<String,String> settings;
    private static KeyPair providerKey;
    private static int assertions;
    private static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    private static void set(Object o,String k,Object v)throws Exception{Field f=o.getClass().getDeclaredField(k);f.setAccessible(true);f.set(o,v);}
    private static Map<String,Object> map(Object...args){Map<String,Object> m=new HashMap<>();for(int i=0;i<args.length;i+=2)m.put(args[i].toString(),args[i+1]);return m;}
    private static Map<String,Object> copy(Map<String,Object> m){return m==null?null:new HashMap<>(m);}
    private static void rejected(Runnable r){try{r.run();throw new AssertionError("Unsafe operation accepted");}catch(RuntimeException expected){assertions++;}}
    private static byte[] body(String no){return JSON.toJSONBytes(map("client_sn",no,"sn",TRADE,"total_amount","950","order_status","PAID"));}
    private static String signed(byte[] raw)throws Exception{Signature s=Signature.getInstance("SHA256withRSA");s.initSign(providerKey.getPrivate());s.update(raw);return Base64.getEncoder().encodeToString(s.sign());}
    private static ShouqianbaGateway.Trade trade(String no,String status){return trade(no,status,"2026102200000000000001");}
    private static ShouqianbaGateway.Trade trade(String no,String status,String channelNo){return new ShouqianbaGateway.Trade(new JSONObject(map("client_sn",no,"sn",TRADE,"trade_no",channelNo,"total_amount","950","net_amount","950","order_status",status,"payway","3")));}
    private static class FakeGateway extends ShouqianbaGateway {
        Trade answer=Trade.missing();boolean broken;int queries;
        @Override public Trade query(String no,String expected){check(TERMINAL.equals(expected),"query bound to correct terminal");queries++;if(broken)throw new ServiceException("offline timeout");return answer;}
        @Override public String checkoutUrl(Map<String,Object> p){return ShouqianbaProtocol.checkoutUrl(TERMINAL,"0123456789abcdef0123456789abcdef",p.get("paymentNo").toString(),new BigDecimal(p.get("amount").toString()),"offline","https://www.hanyipaimai.com/#/pages/product/order_detail?id=1&payment=sqb","https://www.hanyipaimai.com/app/shouqianba/notify");}
    }
    private static class Fixture implements PlatformTransactionManager {
        final ReentrantLock mutex=new ReentrantLock();
        Map<String,Object> order=map("orderId",1L,"orderNo","O-OFFLINE-1","userId",2L,"merchantId",7L,"orderType","normal","status","pending_payment","payAmount",new BigDecimal("9.50"),"createdAt",new Date(),"version",0);
        Map<String,Map<String,Object>> rows=new LinkedHashMap<>(),ledger=new HashMap<>();
        Map<String,Object> otherPayment; boolean failOrderUpdate; int updates, inserts;
        final FakeGateway gateway=new FakeGateway(); final ShouqianbaPaymentService service=new ShouqianbaPaymentService();
        final ShouqianbaOrderGuard guard=new ShouqianbaOrderGuard(); final PayPalOrderGuard paypal=new PayPalOrderGuard();
        final ShouqianbaConfiguration config=new ShouqianbaConfiguration(settings::get);
        Fixture() throws Exception {
            AuctionMapper orders=(AuctionMapper)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{AuctionMapper.class},(p,m,a)->{
                switch(m.getName()) {
                    case "selectMerchantById": return map("status","approved");
                    case "selectPlatformShop": return map("merchantId",7L);
                    case "selectOrder":case "lockOrder": return Objects.equals(a[0],1L)&&Objects.equals(a[1],2L)?copy(order):null;
                    case "selectPaymentByNo":return copy(ledger.get(a[0]));
                    case "insertPayment": { Map<String,Object> l=copy((Map<String,Object>)a[0]);check(!ledger.containsKey(l.get("paymentNo")),"duplicate ledger");ledger.put((String)l.get("paymentNo"),l);inserts++;return 1; }
                    case "markPaymentSuccess": { Map<String,Object> l=ledger.get(a[0]);if(l==null||!"pending".equals(l.get("status")))return 0;l.put("status","success");return 1; }
                    case "updateOrderStatus":if(failOrderUpdate)return 0;check(Objects.equals(order.get("status"),a[1]),"unexpected order transition");order.put("status",a[2]);order.put("version",(int)order.get("version")+1);updates++;return 1;
                    default: throw new AssertionError("Unexpected order mapper call "+m.getName());
                }
            });
            ShouqianbaMapper payments=(ShouqianbaMapper)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{ShouqianbaMapper.class},(p,m,a)->{
                switch(m.getName()) {
                    case "storageTables":return 1;
                    case "find":case "lock":return copy(rows.get(a[0]));
                    case "active":return rows.values().stream().filter(r->Objects.equals(r.get("activeOrderId"),a[0])).map(ShouqianbaPaymentChecks::copy).findFirst().orElse(null);
                    case "risk":return rows.values().stream().filter(r->Objects.equals(r.get("orderId"),a[0])&&"review".equals(r.get("status"))).map(ShouqianbaPaymentChecks::copy).findFirst().orElse(null);
                    case "insert":case "update": { Map<String,Object> r=copy((Map<String,Object>)a[0]);rows.put((String)r.get("paymentNo"),r);return 1; }
                    case "list":case "due":return new ArrayList<>(rows.values());
                    default: throw new AssertionError("Unexpected payment mapper call "+m.getName());
                }
            });
            PayPalMapper pp=(PayPalMapper)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{PayPalMapper.class},(p,m,a)->m.getName().equals("storageTables")?2:m.getName().equals("active")?otherPayment:null);
            set(guard,"mapper",payments);set(paypal,"mapper",pp);set(paypal,"sqb",guard);
            Field field=ShouqianbaGateway.class.getDeclaredField("config");field.setAccessible(true);field.set(gateway,config);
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
    private static void pendingChannelNumbers() throws Exception {
        for(String status:Arrays.asList("CREATED","PAY_ERROR"))for(String channelNo:Arrays.asList(null,"")){
            Fixture f=new Fixture();String no=f.create();f.gateway.answer=trade(no,status,channelNo);
            check("pending".equals(f.service.reconcile(no).get("status")),status+" without generated channel number remains pending");
            check(f.inserts==0&&f.updates==0&&f.ledger.isEmpty()&&"pending_payment".equals(f.order.get("status")),"unpaid trade cannot credit");
            check(f.rows.get(no).get("channelTradeNo")==null&&TRADE.equals(f.rows.get(no).get("providerTradeNo")),"only provider trade bound before channel creation");
            f.unthrottle(no);f.service.reconcile(no);check("pending".equals(f.rows.get(no).get("status")),"repeated unpaid query remains pending");
            f.gateway.answer=trade(no,"PAID");f.unthrottle(no);check(Boolean.TRUE.equals(f.service.reconcile(no).get("paid")),"later verified payment completes normally");
            byte[] raw=body(no);f.service.notification(raw,signed(raw));f.unthrottle(no);f.service.reconcile(no);
            check(f.inserts==1&&f.updates==1&&f.ledger.size()==1,"query then duplicate callback and query credit exactly once");
            Object boundChannel=f.rows.get(no).get("channelTradeNo");f.gateway.answer=trade(no,status,channelNo);f.unthrottle(no);f.service.reconcile(no);
            check("completed".equals(f.rows.get(no).get("status"))&&Objects.equals(boundChannel,f.rows.get(no).get("channelTradeNo")),"late unpaid empty channel cannot erase confirmed channel or regress payment");
        }
        Fixture emptyPaid=new Fixture();String en=emptyPaid.create();emptyPaid.gateway.answer=trade(en,"PAID","");
        check("review".equals(emptyPaid.service.reconcile(en).get("status"))&&emptyPaid.inserts==0,"PAID empty channel is still invalid");
        Fixture changed=new Fixture();String cn=changed.create();changed.gateway.answer=trade(cn,"CREATED");changed.service.reconcile(cn);
        changed.gateway.answer=trade(cn,"PAID","different-channel");changed.unthrottle(cn);
        check("review".equals(changed.service.reconcile(cn).get("status"))&&changed.inserts==0,"nonempty channel association cannot change");
        Fixture whitespace=new Fixture();String wn=whitespace.create();whitespace.gateway.answer=trade(wn,"CREATED"," ");
        check("review".equals(whitespace.service.reconcile(wn).get("status"))&&whitespace.inserts==0,"only exact empty channel is ungenerated");
        Fixture unknown=new Fixture();String un=unknown.create();unknown.gateway.answer=trade(un,"PAY_IN_PROGRESS");
        check("review".equals(unknown.service.reconcile(un).get("status"))&&unknown.inserts==0,"business result code is not an order-state alias");
        Fixture wrongAmount=new Fixture();String an=wrongAmount.create();wrongAmount.gateway.answer=new ShouqianbaGateway.Trade(new JSONObject(map("client_sn",an,"sn",TRADE,"trade_no","","total_amount","1","net_amount","1","order_status","CREATED")));
        check("review".equals(wrongAmount.service.reconcile(an).get("status"))&&wrongAmount.inserts==0,"uncreated channel does not weaken amount validation");
        Fixture wrongProvider=new Fixture();String pn=wrongProvider.create();wrongProvider.gateway.answer=new ShouqianbaGateway.Trade(new JSONObject(map("client_sn",pn,"sn","invalid","trade_no","","total_amount","950","net_amount","950","order_status","CREATED")));
        check("review".equals(wrongProvider.service.reconcile(pn).get("status"))&&wrongProvider.inserts==0,"uncreated channel does not weaken provider association validation");
    }
    private static void reviewFirstCause() throws Exception {
        Fixture f=new Fixture();String no=f.create();f.gateway.answer=new ShouqianbaGateway.Trade(new JSONObject(map("client_sn",no,"sn",TRADE,"trade_no","2026102200000000000001","total_amount","950","net_amount","949","order_status","PAID")));
        f.service.reconcile(no);String cause="实收金额与订单不一致，请核查退款或优惠明细";
        check(cause.equals(f.rows.get(no).get("lastError")),"initial review records its exact cause");
        for(String status:Arrays.asList("PAID","CREATED","PAY_ERROR","PAY_CANCELED","REFUNDED","PAY_IN_PROGRESS")){
            f.gateway.answer=trade(no,status);f.unthrottle(no);f.service.reconcile(no);
            check("review".equals(f.rows.get(no).get("status"))&&cause.equals(f.rows.get(no).get("lastError")),"later "+status+" retains review first cause");
        }
        f.gateway.broken=true;f.unthrottle(no);f.service.reconcile(no);
        check(cause.equals(f.rows.get(no).get("lastError"))&&f.rows.get(no).get("leaseUntil")==null,"query exception retains review cause and releases lease");
        f.gateway.broken=false;f.gateway.answer=ShouqianbaGateway.Trade.missing();f.unthrottle(no);f.service.reconcile(no);
        check(cause.equals(f.rows.get(no).get("lastError"))&&f.rows.get(no).get("leaseUntil")==null,"NOT_FOUND retains review cause and releases lease");
        f.gateway.answer=trade(no,"PAID","");f.unthrottle(no);f.service.reconcile(no);
        check(cause.equals(f.rows.get(no).get("lastError"))&&f.rows.get(no).get("leaseUntil")==null,"verification failure retains review cause and releases lease");
        check(f.inserts==0&&f.updates==0&&f.ledger.isEmpty()&&"pending_payment".equals(f.order.get("status")),"review is never automatically credited or released");
        for(String missing:Arrays.asList(null,""," ")){
            f.rows.get(no).put("lastError",missing);f.gateway.answer=trade(no,"PAID");f.unthrottle(no);f.service.reconcile(no);
            check("已关闭或待核查付款出现收款，请人工核对".equals(f.rows.get(no).get("lastError")),"review without first cause records the current reason");
        }
    }
    public static void main(String[] args)throws Exception{
        KeyPairGenerator keys=KeyPairGenerator.getInstance("RSA");keys.initialize(2048);providerKey=keys.generateKeyPair();
        Path dir=Files.createTempDirectory("sqb-checks-"),pub=dir.resolve("public.pem"),terminal=dir.resolve("terminal.json");
        try{
            String pem="-----BEGIN PUBLIC KEY-----\n"+Base64.getEncoder().encodeToString(providerKey.getPublic().getEncoded())+"\n-----END PUBLIC KEY-----";
            Files.write(pub,pem.getBytes(StandardCharsets.US_ASCII));
            Files.write(terminal,JSON.toJSONBytes(map("app_id","2026102000013679","device_id","hanyi-www-h5-prod-v1","terminal_sn",TERMINAL,"terminal_key","0123456789abcdef0123456789abcdef")));
            settings=new HashMap<>();settings.put("SQB_ENABLED","true");settings.put("SQB_TERMINAL_FILE",terminal.toString());settings.put("SQB_PUBLIC_KEY_FILE",pub.toString());
            Fixture f=new Fixture();check(f.service.ready(),"ready fixture");settings.put("SQB_ENABLED","false");rejected(()->f.create());settings.put("SQB_ENABLED","true");
            settings.put("SQB_PUBLIC_KEY_FILE",dir.resolve("absent.pem").toString());check(!f.service.ready(),"missing key fail closed");settings.put("SQB_PUBLIC_KEY_FILE",pub.toString());
            String no=f.create();check(no.matches("SQ[a-f0-9]{30}")&&no.equals(f.create())&&f.rows.size()==1,"create retry reuses single payment");
            check(f.paypal.blocksPayment(1L),"pending protects auto cancellation");rejected(()->f.paypal.requireNoPendingPayment(1L));rejected(()->f.paypal.requireNoAlipayPayment(1L));rejected(()->f.paypal.requireFulfillmentAllowed(1L));
            rejected(()->f.service.status(99L,1L,no));rejected(()->f.service.create(99L,1L));
            byte[] good=body(no);String signature=signed(good);f.gateway.answer=trade(no,"PAID");
            rejected(()->f.service.notification(body("SQ000000000000000000000000000000"),signature));
            rejected(()->f.service.notification(good,"invalid"));
            byte[] wrong=JSON.toJSONBytes(map("client_sn",no,"sn",TRADE,"total_amount","1"));String wrongSig=signed(wrong);rejected(()->f.service.notification(wrong,wrongSig));
            check(f.inserts==0,"invalid notifications cannot credit");
            f.failOrderUpdate=true;rejected(()->f.service.notification(good,signature));check(f.ledger.isEmpty()&&"pending".equals(f.rows.get(no).get("status")),"rollback covers ledger and order");f.failOrderUpdate=false;
            ExecutorService pool=Executors.newFixedThreadPool(4);try{List<Future<?>> calls=new ArrayList<>();for(int i=0;i<12;i++)calls.add(pool.submit(()->f.service.notification(good,signature)));for(Future<?> c:calls)c.get();}finally{pool.shutdownNow();}
            check(f.inserts==1&&f.updates==1&&"pending_shipment".equals(f.order.get("status")),"duplicate concurrent callbacks credit once");f.paypal.requireFulfillmentAllowed(1L);
            f.gateway.answer=trade(no,"CREATED");f.service.notification(good,signature);check("completed".equals(f.rows.get(no).get("status")),"old pending cannot regress paid");
            f.gateway.answer=trade(no,"REFUNDED");f.service.notification(good,signature);check("review".equals(f.rows.get(no).get("status")),"requery overrides stale paid callback after refund");rejected(()->f.paypal.requireFulfillmentAllowed(1L));
            Fixture q=new Fixture();String qn=q.create();q.gateway.answer=trade(qn,"PAID");check(Boolean.TRUE.equals(q.service.status(2L,1L,qn).get("paid")),"query repairs missed callback");check(q.inserts==1,"query inserts once");
            Fixture pending=new Fixture();String pn=pending.create();pending.rows.get(pn).put("payableUntil",new Date(0));check("pending".equals(pending.service.status(2L,1L,pn).get("status")),"absent provider trade never releases signed link");pending.gateway.broken=true;pending.unthrottle(pn);check("pending".equals(pending.service.status(2L,1L,pn).get("status")),"timeout retains lock");
            pending.gateway.broken=false;pending.unthrottle(pn);pending.gateway.answer=trade(pn,"PAY_CANCELED");check("closed".equals(pending.service.status(2L,1L,pn).get("status")),"confirmed canceled releases lock");pending.paypal.requireNoPendingPayment(1L);
            pending.gateway.answer=trade(pn,"PAID");byte[] late=body(pn);pending.service.notification(late,signed(late));check("review".equals(pending.rows.get(pn).get("status"))&&pending.inserts==0,"late payment held");rejected(()->pending.paypal.requireNoPendingPayment(1L));
            Fixture amount=new Fixture();String an=amount.create();amount.gateway.answer=new ShouqianbaGateway.Trade(new JSONObject(map("client_sn",an,"sn",TRADE,"total_amount","1","net_amount","1","order_status","PAID")));check("review".equals(amount.service.status(2L,1L,an).get("status"))&&amount.inserts==0,"wrong query amount held");
            Fixture clash=new Fixture();clash.otherPayment=map("status","created");rejected(()->clash.create());check(clash.rows.isEmpty(),"PayPal blocks SQB");
            Fixture merchant=new Fixture();merchant.order.put("merchantId",8L);merchant.create();check(merchant.rows.size()==1,"approved merchant supported");
            Fixture auction=new Fixture();auction.order.put("orderType","auction");String ac=auction.create();auction.gateway.answer=trade(ac,"PAID");check(Boolean.TRUE.equals(auction.service.status(2L,1L,ac).get("paid")),"auction supported");
            Fixture expired=new Fixture();expired.order.put("createdAt",new Date(0));rejected(()->expired.create());
            pendingChannelNumbers();reviewFirstCause();
            for(String invalid:Arrays.asList("{\"x\":1,\"x\":2}","{} {}","[]")){byte[] raw=invalid.getBytes(StandardCharsets.UTF_8);String sig=signed(raw);rejected(()->f.gateway.verifyNotification(raw,sig));}
            Configuration mybatis=new Configuration();try(java.io.InputStream in=ShouqianbaPaymentChecks.class.getResourceAsStream("/mapper/auction/ShouqianbaMapper.xml")){new XMLMapperBuilder(in,mybatis,"ShouqianbaMapper.xml",mybatis.getSqlFragments()).parse();}check(mybatis.hasStatement("com.ruoyi.auction.mapper.ShouqianbaMapper.due"),"mapper parsed");
            try(java.io.InputStream in=ShouqianbaPaymentChecks.class.getResourceAsStream("/mapper/auction/AuctionMapper.xml")){new XMLMapperBuilder(in,mybatis,"AuctionMapper.xml",mybatis.getSqlFragments()).parse();}
            String lockSql=mybatis.getMappedStatement("com.ruoyi.auction.mapper.AuctionMapper.lockOrder").getBoundSql(map("orderId",1L,"userId",2L)).getSql();
            check(lockSql.contains("created_at AS createdAt")&&lockSql.contains("payment_deadline AS paymentDeadline"),"locked real order mapping supplies ordinary and auction deadlines");
            System.out.println("PASS Shouqianba: "+assertions+" assertions; real RSA signatures, ownership, exact amounts, rollback, concurrent duplicate notifications, requery, expired-link lock, refunds, cross-channel protection, merchant/auction, pending channel creation, immutable review cause, strict JSON, real order mapper fields. OFFLINE ONLY.");
        }finally{Files.deleteIfExists(pub);Files.deleteIfExists(terminal);Files.deleteIfExists(dir);}
    }
}
