package com.ruoyi.auction.live;

import java.math.*;
import java.util.*;
import java.nio.file.*;
import java.lang.reflect.*;
import com.alibaba.fastjson2.*;
import com.ruoyi.auction.mapper.*;
import com.ruoyi.auction.service.*;
import org.springframework.core.env.StandardEnvironment;
import static com.ruoyi.auction.live.LiveRules.*;

/** Isolated real SQL ledger with a deterministic PayPal adapter: never sends money or HTTP. */
public class PayPalCreditChecks extends CreditBonusChecks {
 PayPalCreditRefunds refunds;PayPalMapper pp;PayPalPaymentService service;Fake remote;Method inspect;
 static class Fake extends PayPalRestClient {
  Map<String,JSONObject> orders=new HashMap<>(),refunds=new HashMap<>(),byRequest=new HashMap<>();
  List<String> requests=new ArrayList<>();String next="COMPLETED";boolean timeoutOnce, omitRefund;
  Fake(PayPalConfiguration c){super(c);}
  JSONObject copy(JSONObject v){return JSON.parseObject(v.toJSONString());}
  @Override public JSONObject getOrder(String id){JSONObject o=copy(orders.get(id));if(omitRefund)o.getJSONArray("purchase_units").getJSONObject(0).getJSONObject("payments").remove("refunds");return o;}
  @Override public JSONObject getRefund(String id){return copy(refunds.get(id));}
  @Override public JSONObject refundCapture(String capture,JSONObject body,String request){
   requests.add(request);
   JSONObject r=byRequest.get(request);
   if(r==null){
    r=copy(body);r.put("id","REF"+UUID.randomUUID().toString().replace("-",""));r.put("status",next);byRequest.put(request,r);refunds.put(r.getString("id"),r);
    for(JSONObject o:orders.values()){JSONObject p=o.getJSONArray("purchase_units").getJSONObject(0).getJSONObject("payments");if(capture.equals(p.getJSONArray("captures").getJSONObject(0).getString("id"))){JSONArray list=p.getJSONArray("refunds");if(list==null){list=new JSONArray();p.put("refunds",list);}list.add(r);}}
   }
   if(timeoutOnce){timeoutOnce=false;throw new RuntimeException("Simulated timeout after provider accepted");}
   return copy(r);
  }
 }
 public static void main(String[]args)throws Exception{
  if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated database only");
  ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
  PayPalCreditChecks t=new PayPalCreditChecks();t.setup(args[0]);t.prepare();t.wire();
  Map<String,Object> old=t.db.one("SELECT * FROM auc_feature_config WHERE id=1");
  try{t.checkPayPal();}finally{t.db.update("UPDATE auc_feature_config SET payload=?,revision=?,updated_by=? WHERE id=1",old.get("payload"),old.get("revision"),old.get("updated_by"));}
  System.out.println("PASS PayPal recharge: actual capture handler exact-once CNY/bonus credit; original USD proportional/cumulative rounding; principal-first spend and restoration; used-bonus deduction; full/partial original-route refunds; timeout and provider-PENDING retries; webhook-before-response; duplicate completion; wrong amount/payee/capture and unrelated provider refunds freeze; stale quote and risk event rejection; no external requests or real funds");
 }
 void wire()throws Exception{
  String sql=Files.readString(Paths.get("deploy/database/migrations/20261112-credit-paypal.sql"));for(int i=0;i<2;i++)for(String s:sql.split(";"))if(!s.trim().isEmpty())db.jdbc.execute(s);
  Field field=PayPalOrderGuard.class.getDeclaredField("mapper");field.setAccessible(true);pp=(PayPalMapper)field.get(commerce.paymentGuard);
  PayPalConfiguration config=new PayPalConfiguration(new StandardEnvironment()){
   @Override public boolean ready(){return true;}@Override public boolean credentialsReady(){return true;}
   @Override public String environment(){return "sandbox";}@Override public String merchantId(){return "TESTMERCHANT";}
  };
  refunds=new PayPalCreditRefunds();refunds.db=db;refunds.orders=mapper;refunds.payments=pp;refunds.config=config;refunds.transactions=tx.getTransactionManager();remote=new Fake(config);refunds.client=remote;wallet.paypal=refunds;
  service=new PayPalPaymentService();set(service,"orders",mapper);set(service,"guard",commerce.paymentGuard);set(service,"payments",pp);set(service,"config",config);set(service,"client",remote);set(service,"transactionManager",tx.getTransactionManager());set(service,"creditWallet",wallet);set(service,"creditRefunds",refunds);
  inspect=PayPalPaymentService.class.getDeclaredMethod("inspectOrder",String.class,JSONObject.class);inspect.setAccessible(true);
 }
 void inspect(String no,JSONObject o)throws Exception{try{inspect.invoke(service,no,o);}catch(InvocationTargetException e){throw (RuntimeException)e.getCause();}}
 JSONObject amount(String value){JSONObject a=new JSONObject();a.put("currency_code","USD");a.put("value",value);return a;}
 Map<String,Object> ppBatch(long uid,String cny,String usd)throws Exception{
  Map<String,Object>b=run(()->wallet.create(uid,promo(cny)));long oid=id(b.get("orderId"));Map<String,Object>o=mapper.selectOrder(oid,uid);String no="PP"+UUID.randomUUID().toString().replace("-","");
  Map<String,Object>p=map("paymentNo",no,"orderId",oid,"orderNo",o.get("orderNo"),"userId",uid,"merchantId",o.get("merchantId"),"environment","sandbox","expectedMerchantId","TESTMERCHANT","originalAmount",new BigDecimal(cny),"amount",new BigDecimal(usd),"currency","USD","rate",new BigDecimal("6.67"),"rateUpdatedAt",new Date(),"expiresAt",new Date(System.currentTimeMillis()+60000),"payableUntil",new Date(System.currentTimeMillis()+3600000),"status","capturing","createRequestId",UUID.randomUUID().toString(),"captureRequestId",UUID.randomUUID().toString(),"refundRequestId",UUID.randomUUID().toString());
  pp.insert(p);String po="ORDER"+oid,cap="CAPTURE"+oid;db.update("UPDATE auc_paypal_payment SET active_order_id=?,provider_order_id=?,capture_started_at=NOW() WHERE payment_no=?",oid,po,no);
  JSONObject capture=new JSONObject(map("id",cap,"status","COMPLETED","amount",amount(usd)));
  JSONObject payment=new JSONObject();payment.put("captures",Collections.singletonList(capture));
  JSONObject unit=new JSONObject(map("reference_id",String.valueOf(oid),"custom_id",no,"amount",amount(usd),"payee",map("merchant_id","TESTMERCHANT"),"payments",payment));
  JSONObject cloud=new JSONObject(map("id",po,"status","COMPLETED","purchase_units",Collections.singletonList(unit)));
  cloud=JSON.parseObject(cloud.toJSONString());remote.orders.put(po,cloud);inspect(no,cloud);inspect(no,cloud);
  eq(pp.find(no).get("status"),"completed");eq(mapper.selectOrder(oid,uid).get("status"),"completed");eq(db.count("SELECT COUNT(*) FROM auc_credit_tx WHERE tx_no=?","CREDIT_"+oid),1);
  b.put("payment_no",no);b.put("providerOrderId",po);return b;
 }
 Map<String,Object> ppQuote(long rid,String gross){Map<String,Object>b=db.one("SELECT * FROM auc_credit_recharge WHERE id=?",rid);Map<String,Object>q=refundBody(rid,gross);Map<String,Object>v=(Map<String,Object>)q.get("refundQuote");v.putAll(refunds.quote(b,new BigDecimal(v.get("amount").toString())));return q;}
 Map<String,Object> request(Map<String,Object>b,String gross){long rid=id(b.get("id"));long uid=id(db.one("SELECT user_id FROM auc_credit_recharge WHERE id=?",rid).get("user_id"));return run(()->wallet.requestRefund(uid,rid,ppQuote(rid,gross)));}
 void process(Map<String,Object>b,Map<String,Object>f){refunds.process(map("id",f.get("id"),"payment_no",b.get("payment_no")),wallet::completeRefund);}
 void status(Map<String,Object>f,String want){eq(db.one("SELECT status FROM auc_credit_refund WHERE id=?",f.get("id")).get("status"),want);}
 void checkPayPal()throws Exception{
  CommerceFeatureConfig cfg=new CommerceFeatureConfig();cfg.db=db;Map<String,Object>c=cfg.read();c.put("bonusEnabled",true);c.put("bonusTiers",Collections.singletonList(map("amount",100,"bonus",10)));run(()->cfg.save(c,"test"));adult(buyer);adult(other);
  Map<String,Object>b=ppBatch(buyer,"100","14.99");moneyEq(credit(buyer),"110");
  long principal=order(buyer,"100","normal"),gift=order(buyer,"8","normal");payCredit(principal,buyerToken);payCredit(gift,buyerToken);moneyEq(credit(buyer),"2");restoreOrder(buyer,principal,"100");
  long rid=id(b.get("id"));Map<String,Object>q=ppQuote(rid,"100");moneyEq(((Map<?,?>)q.get("refundQuote")).get("amount"),"92");moneyEq(((Map<?,?>)q.get("refundQuote")).get("refundCurrencyAmount"),"13.79");
  Map<String,Object>bad=ppQuote(rid,"100");((Map<String,Object>)bad.get("refundQuote")).put("refundCurrencyAmount","14.99");denied(()->run(()->wallet.requestRefund(buyer,rid,bad)));moneyEq(credit(buyer),"102");
  Map<String,Object>f=run(()->wallet.requestRefund(buyer,rid,q));eq(run(()->wallet.requestRefund(buyer,rid,q)).get("id"),f.get("id"));moneyEq(credit(buyer),"0");process(b,f);status(f,"completed");process(b,f);eq(remote.requests.size(),1);moneyEq(db.one("SELECT refunded_amount FROM auc_credit_recharge WHERE id=?",rid).get("refunded_amount"),"92");
  restoreOrder(buyer,gift,"8");moneyEq(credit(buyer),"8");Map<String,Object>last=request(b,"8");moneyEq(db.one("SELECT amount FROM auc_credit_paypal_refund WHERE refund_id=?",last.get("id")).get("amount"),"1.20");process(b,last);status(last,"completed");eq(pp.find(b.get("payment_no").toString()).get("status"),"refunded");moneyEq(db.one("SELECT SUM(amount) a FROM auc_credit_paypal_refund WHERE payment_no=?",b.get("payment_no")).get("a"),"14.99");
  // Provider timeout after acceptance: recover our exact invoice from the queried order without a second POST.
  Map<String,Object>t=ppBatch(other,"10","1.50");Map<String,Object>tf=request(t,"5");remote.timeoutOnce=true;int before=remote.requests.size();process(t,tf);status(tf,"pending");process(t,tf);status(tf,"completed");eq(remote.requests.size(),before+1);moneyEq(credit(other),"5");
  // Known pending refund, signed callback can associate identity but cannot complete the wallet.
  Map<String,Object>pending=request(t,"5");remote.next="PENDING";process(t,pending);status(pending,"pending");String ref=db.one("SELECT provider_refund_id FROM auc_credit_paypal_refund WHERE refund_id=?",pending.get("id")).get("provider_refund_id").toString();
  JSONObject response=remote.refunds.get(ref);response.put("status","COMPLETED");eq(refunds.notice(pp.find(t.get("payment_no").toString()),response),true);status(pending,"pending");process(t,pending);status(pending,"completed");moneyEq(credit(other),"0");remote.next="COMPLETED";
  // Refuse tiny rounded-zero USD; cumulative rounds to the original receipt, not today's FX.
  Map<String,Object>tiny=ppBatch(other,"10","1.50");denied(()->request(tiny,"0.01"));Map<String,Object>t1=request(tiny,"0.10");moneyEq(db.one("SELECT amount FROM auc_credit_paypal_refund WHERE refund_id=?",t1.get("id")).get("amount"),"0.02");process(tiny,t1);Map<String,Object>t2=request(tiny,"0.10");moneyEq(db.one("SELECT amount FROM auc_credit_paypal_refund WHERE refund_id=?",t2.get("id")).get("amount"),"0.01");process(tiny,t2);
  // A related risk notification blocks spending immediately, before any reconciliation worker runs.
  String no=tiny.get("payment_no").toString(),event="EVENT"+UUID.randomUUID();pp.insertEvent(map("environment","sandbox","eventId",event,"eventType","CUSTOMER.DISPUTE.CREATED","payload",JSON.toJSONString(map("payment",no))));long blocked=order(other,"1","normal");denied(()->payCredit(blocked,otherToken));pp.updateEvent(map("environment","sandbox","eventId",event,"status","processed","lastError",null));
  // Unknown provider refund or a changed payee/capture/amount must freeze the remaining batch.
  for(String kind:Arrays.asList("foreign","payee","capture","amount")){
   long uid=user("PayPal mismatch "+kind);adult(uid);Map<String,Object>x=ppBatch(uid,"10","1.50"),xf=request(x,"2");JSONObject cloud=remote.orders.get(x.get("providerOrderId").toString()),u=cloud.getJSONArray("purchase_units").getJSONObject(0),pay=u.getJSONObject("payments");
   if("foreign".equals(kind))pay.put("refunds",Collections.singletonList(new JSONObject(map("id","EXTERNAL12345","status","COMPLETED","amount",amount("0.30")))));
   if("payee".equals(kind))u.getJSONObject("payee").put("merchant_id","WRONGMERCHANT");
   if("capture".equals(kind))pay.getJSONArray("captures").getJSONObject(0).put("id","WRONGCAPTURE");
   if("amount".equals(kind))pay.getJSONArray("captures").getJSONObject(0).getJSONObject("amount").put("value","1.49");
   process(x,xf);status(xf,"pending");eq(pp.find(x.get("payment_no").toString()).get("status"),"review");moneyEq(credit(uid),"0");moneyEq(wallet.read(uid).get("frozenBalance"),"8");
  }
 }
}
