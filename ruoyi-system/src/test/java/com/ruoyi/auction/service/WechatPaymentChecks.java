package com.ruoyi.auction.service;
import java.util.*;
import java.util.concurrent.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import com.alibaba.fastjson2.*;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.auction.live.LiveService;
import com.ruoyi.auction.live.LiveCommerce;
import com.ruoyi.auction.live.LiveImageAppraisals;
import com.ruoyi.auction.live.LiveImageAppraisalSettings;
import com.ruoyi.auction.mapper.*;
import org.springframework.jdbc.datasource.*;
import org.springframework.core.io.ClassPathResource;
import org.mybatis.spring.*;
import static com.ruoyi.auction.live.LiveRules.*;
/** Isolated SQL and synthetic cryptographic receipts only. Never calls WeChat or production. */
public class WechatPaymentChecks {
 static int checks; static void check(boolean ok,String why){checks++;if(!ok)throw new AssertionError(why);}
 static void deny(Runnable work){try{work.run();throw new AssertionError("Unsafe operation accepted");}catch(RuntimeException expected){checks++;}}
 static void set(Object o,String name,Object value)throws Exception{Class<?> c=o.getClass();while(c!=null){try{java.lang.reflect.Field f=c.getDeclaredField(name);f.setAccessible(true);f.set(o,value);return;}catch(NoSuchFieldException e){c=c.getSuperclass();}}throw new AssertionError(name);}
 static class Gateway extends WechatGateway {
  final Map<String,JSONObject> answers=new ConcurrentHashMap<>();final Map<String,Map<String,Object>> payments=new ConcurrentHashMap<>();volatile boolean timeout,refundPending;int refundCalls;
  @Override public JSONObject prepay(Map<String,Object> p,String ip){String no=p.get("payment_no").toString();payments.put(no,p);answers.putIfAbsent(no,JSONObject.of("out_trade_no",no,"appid",p.get("expected_appid"),"mchid",p.get("expected_mchid"),"trade_state","NOTPAY"));if(timeout)throw new ProviderFailure("UNCERTAIN");return JSONObject.of("h5_url","https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id="+no,"prepay_id",no);}
  @Override public JSONObject query(String no){if(timeout)throw new ProviderFailure("UNCERTAIN");JSONObject v=answers.get(no);if(v==null)throw new ProviderFailure("ORDER_NOT_EXIST");return v;}
  @Override public void close(String no){if(timeout)throw new ProviderFailure("UNCERTAIN");if("SUCCESS".equals(query(no).getString("trade_state")))throw new ProviderFailure("ORDERPAID");query(no).put("trade_state","CLOSED");}
  @Override public JSONObject jsapi(String token){return JSONObject.of("package","prepay_id="+token);}
  @Override public JSONObject notification(String body,String serial,String signature,String timestamp,String nonce,String type){return JSON.parseObject(body);}
  @Override public String openid(String code){return "openid_synthetic_authorized";}
  @Override public JSONObject refund(Map<String,Object> p,String request,BigDecimal amount){refundCalls++;return JSONObject.of("out_trade_no",p.get("payment_no"),"out_refund_no",request,"transaction_id",p.get("provider_trade_no"),"refund_id","420000000000001","status",refundPending?"PROCESSING":"SUCCESS","amount",JSONObject.of("total",cents(p.get("amount")),"refund",cents(amount),"currency","CNY"));}
  void success(String no){Map<String,Object> p=payments.get(no);answers.put(no,JSONObject.of("out_trade_no",no,"appid",p.get("expected_appid"),"mchid",p.get("expected_mchid"),"trade_state","SUCCESS","trade_type","JSAPI".equals(p.get("mode"))?"JSAPI":"MWEB","transaction_id","T"+no,"success_time",java.time.OffsetDateTime.now().toString(),"payer",JSONObject.of("openid",p.get("openid")),"amount",JSONObject.of("total",cents(p.get("amount")),"currency","CNY")));}
 }
 LiveStore db;AuctionMapper orders;WechatPaymentService pay=new WechatPaymentService();WechatRefunds refunds=new WechatRefunds();WechatOrderGuard guard=new WechatOrderGuard();PayPalOrderGuard shared=new PayPalOrderGuard();WechatAuthorization auth=new WechatAuthorization();Gateway remote=new Gateway();long uid,room,expert;String token="local-wx-"+UUID.randomUUID();
 final LiveImageAppraisals appraisals=new LiveImageAppraisals();
 WechatConfiguration config=new WechatConfiguration(){@Override public boolean credentialsReady(){return true;}@Override public boolean ready(String mode){return enabled&&Arrays.asList("H5","JSAPI").contains(mode);}};
 void setup(String url)throws Exception{
  DriverManagerDataSource source=new DriverManagerDataSource(url,"root","");source.setDriverClassName("com.mysql.cj.jdbc.Driver");db=new LiveStore(source);
  for(int round=0;round<2;round++)for(String part:Files.readString(Paths.get("deploy/database/migrations/20261114-wechat-pay.sql")).split(";"))if(!part.trim().isEmpty())db.update(part);
  SqlSessionFactoryBean factory=new SqlSessionFactoryBean();factory.setDataSource(source);factory.setMapperLocations(new ClassPathResource("mapper/auction/AuctionMapper.xml"),new ClassPathResource("mapper/auction/PayPalMapper.xml"),new ClassPathResource("mapper/auction/ShouqianbaMapper.xml"),new ClassPathResource("mapper/auction/AlipayMapper.xml"));SqlSessionTemplate session=new SqlSessionTemplate(factory.getObject());orders=session.getMapper(AuctionMapper.class);
  DataSourceTransactionManager tm=new DataSourceTransactionManager(source);guard.db=db;set(shared,"mapper",session.getMapper(PayPalMapper.class));set(shared,"wechat",guard);
  ShouqianbaOrderGuard sqb=new ShouqianbaOrderGuard();set(sqb,"mapper",session.getMapper(ShouqianbaMapper.class));AlipayOrderGuard alipay=new AlipayOrderGuard();set(alipay,"mapper",session.getMapper(AlipayMapper.class));
  config.enabled=true;config.appid="wx0123456789abcdef";config.mchid="1234567890";remote.config=config;
  pay.orders=orders;pay.db=db;pay.config=config;pay.gateway=remote;pay.guard=guard;pay.paypal=shared;pay.sqb=sqb;pay.alipay=alipay;pay.transactions=tm;
  refunds.orders=orders;refunds.db=db;refunds.config=config;refunds.gateway=remote;refunds.guard=guard;refunds.transactions=tm;
  auth.payments=pay;auth.config=config;auth.gateway=remote;
  uid=db.insert("INSERT INTO auc_user(phone,password_hash,nickname) VALUES(?,'disabled-test-login','微信支付离线验收')","test:"+UUID.randomUUID().toString().substring(0,14));
  expert=db.insert("INSERT INTO auc_user(phone,password_hash,nickname) VALUES(?,'disabled-test-login','隔离测试专家')","test:"+UUID.randomUUID().toString().substring(0,14));
  room=db.insert("INSERT INTO live_room(title,host_user_id,mode,status) VALUES('离线微信鉴宝',?,'appraisal','preview')",expert);
  db.update("INSERT INTO auc_user_token(user_id,token_hash,device,expires_at) VALUES(?,?,'test',DATE_ADD(NOW(),INTERVAL 1 HOUR))",uid,WechatAuthorization.hash(token));
  AuctionAppService app=new AuctionAppService();set(app,"mapper",orders);
  LiveService live=new LiveService();set(live,"db",db);set(live,"app",app);set(live,"enabled",true);
  LiveCommerce commerce=new LiveCommerce();set(commerce,"orders",orders);set(commerce,"db",db);set(commerce,"paymentGuard",shared);
  LiveImageAppraisalSettings settings=new LiveImageAppraisalSettings();set(settings,"db",db);
  set(appraisals,"db",db);set(appraisals,"live",live);set(appraisals,"settings",settings);set(appraisals,"commerce",commerce);
 }
 long businessOrder(String type){Map<String,Object> o=map("orderNo","WXTEST"+UUID.randomUUID().toString().replace("-",""),"userId",uid,"merchantId",PlatformShop.merchantId(orders),"orderType",type,"status","pending_payment","goodsAmount",new BigDecimal("9.50"),"payAmount",new BigDecimal("9.50"),"freightAmount",BigDecimal.ZERO,"discountAmount",BigDecimal.ZERO,"addressSnapshot","{}","buyerRemark","synthetic test only");orders.insertOrder(o);return id(o.get("orderId"));}
 long imageOrder(String urgency){
  long oid=businessOrder("live_appraisal");
  long eid=db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds,amount,order_id) VALUES(?,?,'image',?,'payment_due',0,9.50,?)",room,uid,UUID.randomUUID().toString(),oid);
  db.update("INSERT INTO live_image_appraisal(entry_id,expert_user_id,urgency,response_seconds) VALUES(?,?,?,?)",eid,expert,urgency,"normal".equals(urgency)?86400:1800);
  return oid;
 }
 long order(){return imageOrder("normal");}
 void assertOutsideScope(long oid) {
  for (String mode : Arrays.asList("JSAPI","H5")) {
   check(Boolean.FALSE.equals(pay.configuration(uid,oid,mode).get("eligible")),"other business order is ineligible for "+mode);
   deny(()->pay.create(uid,oid,mode,"127.0.0.1"));
  }
  deny(()->auth.begin(uid,oid,token));
  check(guard.active(oid)==null,"no native payment reserved for out-of-scope order");
 }
 void scope(){
  for(String type:Arrays.asList("normal","auction","live_gift","live_deposit","live_gift_recharge","live_appraisal"))assertOutsideScope(businessOrder(type));
  assertOutsideScope(imageOrder("urgent"));
  long linked=order();
  db.update("UPDATE live_entry SET kind='paid' WHERE order_id=?",linked);
  assertOutsideScope(linked);
  long mismatch=order();
  db.update("UPDATE live_entry SET amount=8.50 WHERE order_id=?",mismatch);
  assertOutsideScope(mismatch);
  long standard=order();
  for(String mode:Arrays.asList("JSAPI","H5"))
   check(Boolean.TRUE.equals(pay.configuration(uid,standard,mode).get("eligible")),"ordinary image appraisal is eligible in "+mode);
  db.update("INSERT INTO auc_sqb_payment(payment_no,order_id,order_no,user_id,merchant_id,environment,expected_terminal_sn,amount,status,active_order_id,payable_until) SELECT CONCAT('SQTEST',order_id),order_id,order_no,user_id,merchant_id,'test','fixture',pay_amount,'pending',order_id,DATE_ADD(NOW(),INTERVAL 20 MINUTE) FROM auc_order WHERE order_id=?",standard);
  deny(()->create(standard));
  check(guard.active(standard)==null,"active Shouqianba charge prevents a second native reservation");
 }
 String legacyReservation(long oid){
  String no="WX"+UUID.randomUUID().toString().replace("-","").substring(0,30);
  db.update("INSERT INTO auc_wechat_payment(payment_no,order_id,user_id,merchant_id,active_order_id,expected_mchid,expected_appid,amount,mode,status,payable_until) VALUES(?,?,?,?,?,?,?,9.50,'H5','pending',DATE_ADD(NOW(),INTERVAL 20 MINUTE))",no,oid,uid,PlatformShop.merchantId(orders),oid,config.mchid,config.appid);
  remote.prepay(pay.payment(no),"127.0.0.1");
  return no;
 }
 void legacy(){
  long oid=businessOrder("normal");
  String no=legacyReservation(oid);
  Map<String,Object> cfg=pay.configuration(uid,oid,"H5");
  check(Boolean.FALSE.equals(cfg.get("eligible")) && cfg.get("activePayment")!=null,"historical reservation remains visible while new payments are ineligible");
  deny(()->shared.requireNoPendingPayment(oid));
  remote.success(no);
  pay.notification(remote.query(no).toJSONString(),"fixture","fixture","fixture","fixture",null);
  check(Boolean.TRUE.equals(pay.status(uid,oid,no).get("paid")),"existing merchandise receipt still credits original order");
  check(refunds.refundFull(no,"LEGACY_"+oid,new BigDecimal("9.50")),"old merchandise charge still refundable to original method");
  long unpaid=businessOrder("normal");
  String pending=legacyReservation(unpaid);
  check("closed".equals(pay.close(uid,unpaid,pending).get("status")),"historical uncharged payment can still be closed");
  shared.requireNoPendingPayment(unpaid);
  assertOutsideScope(unpaid);
 }
 void appraisalFulfillment(long oid,String no) {
  long eid=id(db.one("SELECT id FROM live_entry WHERE order_id=?",oid).get("id"));
  for(int retry=0;retry<2;retry++){
   Map<String,Object> record=pay.tx(()->appraisals.read(eid,token));
   check("review_queue".equals(record.get("status")),"confirmed payment unlocks expert review on return and retry");
  }
  check(db.count("SELECT COUNT(*) FROM live_audit WHERE action='image_appraisal_paid' AND subject_id=?",eid)==1,"one queue transition for repeated confirmation");
  check(db.count("SELECT COUNT(*) FROM live_entry e JOIN live_image_appraisal a ON a.entry_id=e.id WHERE e.id=? AND a.expert_user_id=? AND TIMESTAMPDIFF(SECOND,e.paid_at,a.deadline_at)=86400",eid,expert)==1,"expert receives ordinary 24-hour deadline");
  for(int retry=0;retry<2;retry++)pay.tx(()->appraisals.cancel(eid,token));
  check(db.count("SELECT COUNT(*) FROM live_refund WHERE entry_id=? AND order_id=? AND payment_no=? AND channel='wechat' AND request_no=? AND amount=9.50",eid,oid,no,"LR"+eid)==1,"unclaimed cancellation queues one full refund to original WeChat payment");
 }
 void replayPaymentDuringRefund(String no,String refundStatus) {
  JSONObject receipt=remote.query(no);
  for(String state:Arrays.asList("SUCCESS","REFUND")){
   receipt.put("trade_state",state);
   pay.notification(receipt.toJSONString(),"fixture","fixture","fixture","fixture",null);
   check(refundStatus.equals(pay.payment(no).get("status")),"late "+state+" leaves original refund "+refundStatus);
  }
  check(db.count("SELECT COUNT(*) FROM auc_payment WHERE payment_no=?",no)==1,"duplicate payment callback during refund never credits again");
 }
 String create(long oid){return pay.create(uid,oid,"H5","127.0.0.1").get("paymentNo").toString();}
 void reset(String no){db.update("UPDATE auc_wechat_payment SET lease_until=NULL,last_checked_at=NULL WHERE payment_no=?",no);}
 void flow()throws Exception{
  scope();legacy();
  long oid=order();String no=create(oid);check(no.equals(create(oid)),"one merchant payment number across retries");check(shared.blocksPayment(oid),"shared order guard blocks a pending WeChat payment");deny(()->shared.requireNoPendingPayment(oid));deny(()->shared.requireFulfillmentAllowed(oid));deny(()->pay.status(uid+1,oid,no));deny(()->pay.create(uid+1,oid,"H5","127.0.0.1"));
  check("pending".equals(pay.status(uid,oid,no).get("status")),"unpaid query without optional fields stays pending");check(db.count("SELECT COUNT(*) FROM auc_payment WHERE payment_no=?",no)==0,"unpaid does not credit");
  deny(()->pay.notification(remote.query(no).toJSONString(),"fixture","fixture","fixture","fixture",null));
  remote.success(no);reset(no);check(Boolean.TRUE.equals(pay.status(uid,oid,no).get("paid")),"verified paid receipt credited");pay.notification(remote.query(no).toJSONString(),"fixture","fixture","fixture","fixture",null);pay.notification(remote.query(no).toJSONString(),"fixture","fixture","fixture","fixture",null);check(db.count("SELECT COUNT(*) FROM auc_payment WHERE payment_no=? AND status='success'",no)==1,"duplicate receipts credit exactly once");check("pending_shipment".equals(orders.selectOrder(oid,uid).get("status")),"order advances only after verified payment");shared.requireFulfillmentAllowed(oid);
  appraisalFulfillment(oid,no);
  String refundRequest=db.one("SELECT request_no FROM live_refund WHERE order_id=?",oid).get("request_no").toString();
  deny(()->refunds.refundFull(no,refundRequest,new BigDecimal("1.00")));
  remote.refundPending=true;
  check(!refunds.refundFull(no,refundRequest,new BigDecimal("9.50")),"processing is not refund success");
  replayPaymentDuringRefund(no,"refunding");
  deny(()->shared.requireFulfillmentAllowed(oid));
  remote.refundPending=false;
  check(refunds.refundFull(no,refundRequest,new BigDecimal("9.50")),"same refund request confirmed");
  replayPaymentDuringRefund(no,"refunded");
  int before=remote.refundCalls;
  check(refunds.refundFull(no,refundRequest,new BigDecimal("9.50"))&&remote.refundCalls==before,"completed refund retries do not send money twice");
  deny(()->refunds.refundFull(no,"DIFFERENT_"+oid,new BigDecimal("9.50")));
  deny(()->shared.requireFulfillmentAllowed(oid));
  for(String field:Arrays.asList("amount","mchid","appid","out_trade_no","trade_type","transaction_id","success_time")){
   long badOrder=order();String bad=create(badOrder);remote.success(bad);JSONObject t=remote.query(bad);if(field.equals("amount"))t.getJSONObject("amount").put("total",1);else t.put(field,field.equals("transaction_id")?"":"wrong");pay.apply(bad,t);check("review".equals(pay.payment(bad).get("status")),"mismatch held: "+field);check(db.count("SELECT COUNT(*) FROM auc_payment WHERE payment_no=?",bad)==0,"mismatch never credits: "+field);deny(()->shared.requireNoPendingPayment(badOrder));
  }
  long closing=order();String cn=create(closing);check("closed".equals(pay.close(uid,closing,cn).get("status")),"provider-confirmed close releases payment");shared.requireNoPendingPayment(closing);String replacement=create(closing);check(!cn.equals(replacement),"new payment allowed only after confirmed close");remote.success(cn);pay.apply(cn,remote.query(cn));check("review".equals(pay.payment(cn).get("status")),"late paid receipt on a closed payment is held");
  long uncertain=order();remote.timeout=true;deny(()->create(uncertain));String un=guard.active(uncertain).get("payment_no").toString();deny(()->shared.requireNoPendingPayment(uncertain));remote.timeout=false;check(un.equals(create(uncertain)),"lost prepay response reuses reserved payment number");
  long raceOrder=order();ExecutorService pool=Executors.newFixedThreadPool(2);try{Future<String>a=pool.submit(()->create(raceOrder)),b=pool.submit(()->create(raceOrder));check(a.get(15,TimeUnit.SECONDS).equals(b.get(15,TimeUnit.SECONDS)),"concurrent requests reserve a single payment");}finally{pool.shutdownNow();}
  long oauthOrder=order();Map<String,Object> begun=auth.begin(uid,oauthOrder,token);String url=begun.get("url").toString(),browser=begun.get("browser").toString(),state=url.substring(url.indexOf("&state=")+7,url.indexOf("#wechat_redirect"));deny(()->auth.callback(state,"A".repeat(43),"code"));String target=auth.callback(state,browser,"synthetic-code");check(target.contains("wechatAuth="+state),"OAuth callback returns only fixed order destination");deny(()->auth.callback(state,browser,"code"));deny(()->auth.complete(uid,oauthOrder,"other-session",state,browser));deny(()->auth.complete(uid+1,oauthOrder,token,state,browser));auth.complete(uid,oauthOrder,token,state,browser);deny(()->auth.complete(uid,oauthOrder,token,state,browser));check("openid_synthetic_authorized".equals(pay.openid(uid)),"openid bound only after original session resumes");
  String js=pay.create(uid,oauthOrder,"JSAPI","127.0.0.1").get("paymentNo").toString();remote.success(js);remote.query(js).getJSONObject("payer").put("openid","wrong");pay.apply(js,remote.query(js));check("review".equals(pay.payment(js).get("status")),"JSAPI payer identity verified");
  long unpaidJsOrder=order();
  String unpaidJs=pay.create(uid,unpaidJsOrder,"JSAPI","127.0.0.1").get("paymentNo").toString();
  remote.query(unpaidJs).put("payer", new JSONObject());
  check("pending".equals(pay.status(uid,unpaidJsOrder,unpaidJs).get("status")),"JSAPI NOTPAY with empty payer remains pending");
  reset(unpaidJs);
  check("closed".equals(pay.close(uid,unpaidJsOrder,unpaidJs).get("status")),"JSAPI CLOSED with empty payer releases the attempt");
  check(db.count("SELECT COUNT(*) FROM auc_payment WHERE payment_no=?",unpaidJs)==0,"empty unpaid payer never credits an order");
  for(String invalidState:Arrays.asList("SUCCESS","REFUND")){
   long invalidOrder=order();
   String invalid=pay.create(uid,invalidOrder,"JSAPI","127.0.0.1").get("paymentNo").toString();
   remote.success(invalid);
   JSONObject result=remote.query(invalid);
   result.put("trade_state",invalidState);
   result.put("payer",new JSONObject());
   deny(()->pay.validate(pay.payment(invalid),result));
   pay.apply(invalid,result);
   check("review".equals(pay.payment(invalid).get("status")),invalidState+" with empty payer remains held");
   check(db.count("SELECT COUNT(*) FROM auc_payment WHERE payment_no=?",invalid)==0,"missing paid payer never credits");
  }
  long jsOrder=order();
  String jsPaid=pay.create(uid,jsOrder,"JSAPI","127.0.0.1").get("paymentNo").toString();
  remote.success(jsPaid);
  pay.notification(remote.query(jsPaid).toJSONString(),"fixture","fixture","fixture","fixture",null);
  long jsEntry=id(db.one("SELECT id FROM live_entry WHERE order_id=?",jsOrder).get("id"));
  check("review_queue".equals(pay.tx(()->appraisals.read(jsEntry,token)).get("status")),"verified JSAPI payer unlocks expert review");
  long neverCreated=order();remote.timeout=true;deny(()->create(neverCreated));String missing=guard.active(neverCreated).get("payment_no").toString();remote.timeout=false;remote.answers.remove(missing);deny(()->pay.close(uid,neverCreated,missing));check(guard.active(neverCreated)!=null,"missing remote order cannot release a still-payable reservation");db.update("UPDATE auc_wechat_payment SET payable_until=DATE_SUB(NOW(),INTERVAL 1 MINUTE) WHERE payment_no=?",missing);check("closed".equals(pay.close(uid,neverCreated,missing).get("status")),"expired missing remote order safely releases reservation");
  long rollbackOrder=order();String rollback=create(rollbackOrder);remote.success(rollback);AuctionMapper original=pay.orders;
  pay.orders=(AuctionMapper)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{AuctionMapper.class},(proxy,method,args)->{if(method.getName().equals("updateOrderStatus"))return 0;try{return method.invoke(original,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}});
  try{deny(()->pay.apply(rollback,remote.query(rollback)));check(db.count("SELECT COUNT(*) FROM auc_payment WHERE payment_no=?",rollback)==0,"failed order transition rolls back successful ledger insert");check("pending_payment".equals(orders.selectOrder(rollbackOrder,uid).get("status")),"failed transition leaves original order unchanged");}finally{pay.orders=original;}
  AuctionAppService app=new AuctionAppService();deny(()->app.paymentCallback("wechat","synthetic","synthetic","unverified"));
  config.enabled=false;deny(()->create(order()));config.enabled=true;
 }
 static String pem(String kind,byte[] bytes){return "-----BEGIN "+kind+"-----\n"+Base64.getEncoder().encodeToString(bytes)+"\n-----END "+kind+"-----\n";}
 static void crypto()throws Exception{
  KeyPairGenerator generator=KeyPairGenerator.getInstance("RSA");generator.initialize(2048);KeyPair merchant=generator.generateKeyPair(),provider=generator.generateKeyPair();Path dir=Files.createTempDirectory("wechat-offline-keys-");
  try{Path priv=dir.resolve("merchant.pem"),pub=dir.resolve("wechat.pem");Files.writeString(priv,pem("PRIVATE KEY",merchant.getPrivate().getEncoded()));Files.writeString(pub,pem("PUBLIC KEY",provider.getPublic().getEncoded()));WechatConfiguration c=new WechatConfiguration();c.mchid="1234567890";c.appid="wx0123456789abcdef";c.privateKeyPath=priv.toString();c.publicKeyPath=pub.toString();c.merchantSerial="1234567890123456789012345678901234567890";c.publicKeyId="PUB_KEY_ID_123456";c.apiV3Key="0123456789abcdef0123456789abcdef";WechatGateway g=new WechatGateway();g.config=c;
   check(c.returnUrl(1).endsWith("&returned=1"),"H5/OAuth return uses the existing server-verified live return flow");
   check(!c.ready("H5"),"disabled by default");JSONObject params=g.jsapi("synthetic_prepay");Signature verify=Signature.getInstance("SHA256withRSA");verify.initVerify(merchant.getPublic());verify.update((params.getString("appId")+"\n"+params.getString("timeStamp")+"\n"+params.getString("nonceStr")+"\n"+params.getString("package")+"\n").getBytes(StandardCharsets.UTF_8));check(verify.verify(Base64.getDecoder().decode(params.getString("paySign"))),"real JSAPI RSA signature");
   String nonce="123456789012",aad="transaction";Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(c.apiV3Key.getBytes(StandardCharsets.UTF_8),"AES"),new GCMParameterSpec(128,nonce.getBytes(StandardCharsets.UTF_8)));aes.updateAAD(aad.getBytes(StandardCharsets.UTF_8));String cipher=Base64.getEncoder().encodeToString(aes.doFinal("{\"out_trade_no\":\"synthetic\"}".getBytes(StandardCharsets.UTF_8)));
   String body=JSONObject.of("id","local-id","create_time","2026-11-14T00:00:00+08:00","event_type","TRANSACTION.SUCCESS","resource_type","encrypt-resource","resource",JSONObject.of("algorithm","AEAD_AES_256_GCM","ciphertext",cipher,"associated_data",aad,"nonce",nonce),"summary","synthetic").toJSONString();String timestamp=String.valueOf(java.time.Instant.now().getEpochSecond()),headerNonce="notification_nonce";Signature signer=Signature.getInstance("SHA256withRSA");signer.initSign(provider.getPrivate());signer.update((timestamp+"\n"+headerNonce+"\n"+body+"\n").getBytes(StandardCharsets.UTF_8));String sign=Base64.getEncoder().encodeToString(signer.sign());
   check("synthetic".equals(g.notification(body,c.publicKeyId,sign,timestamp,headerNonce,"WECHATPAY2-SHA256-RSA2048").getString("out_trade_no")),"SDK verifies and decrypts real signed AES-GCM notification");deny(()->g.notification(body+" ",c.publicKeyId,sign,timestamp,headerNonce,null));deny(()->g.notification(body,c.publicKeyId,sign,"1",headerNonce,null));deny(()->g.notification(body,"PUB_KEY_ID_999",sign,timestamp,headerNonce,null));
   check(g.h5("https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=synthetic",1).contains("redirect_url=https%3A%2F%2Fwww.hanyipaimai.com"),"H5 return pinned to site");for(String u:Arrays.asList("https://evil.test/cgi-bin/mmpayweb-bin/checkmweb?a=1","http://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?a=1","https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?a=1&redirect_url=https%3A%2F%2Fevil.test"))deny(()->g.h5(u,1));deny(()->WechatGateway.cents("1.001"));deny(()->WechatGateway.cents("-1"));
  }finally{Files.deleteIfExists(dir.resolve("merchant.pem"));Files.deleteIfExists(dir.resolve("wechat.pem"));Files.deleteIfExists(dir);}
 }
 public static void main(String[] args)throws Exception{if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback test database only");((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);crypto();WechatPaymentChecks t=new WechatPaymentChecks();t.setup(args[0]);t.flow();System.out.println("PASS WeChat payment: "+checks+" checks; real RSA/AES-GCM, isolated MySQL transactions, exact amount/merchant/payer, idempotency, cross-channel guard, OAuth/session binding, H5 destination, close and full-refund retry. Synthetic provider only.");}
}
