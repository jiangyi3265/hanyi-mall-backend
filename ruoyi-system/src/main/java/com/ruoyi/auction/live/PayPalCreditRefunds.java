package com.ruoyi.auction.live;

import java.math.*;
import java.util.*;
import java.util.function.*;
import com.alibaba.fastjson2.*;
import com.ruoyi.auction.mapper.*;
import com.ruoyi.auction.service.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.auction.live.LiveRules.*;

/** PayPal refunds use the original USD receipt, never today's exchange rate.
 * Only provider-queried, identity-checked refunds complete the CNY wallet ledger. */
@Service
public class PayPalCreditRefunds {
 @Autowired LiveStore db;
 @Autowired AuctionMapper orders;
 @Autowired PayPalMapper payments;
 @Autowired PayPalConfiguration config;
 @Autowired PayPalRestClient client;
 @Autowired PlatformTransactionManager transactions;
 private static final long RETRY_MS=5*60*60*1000L;
 private static BigDecimal m(Object v){return new BigDecimal(String.valueOf(v)).setScale(2,RoundingMode.UNNECESSARY);}
 private static String s(Object v){return v==null?"":v.toString();}
 private <T>T tx(Supplier<T> work){return new TransactionTemplate(transactions).execute(x->work.get());}
 private <T>T locked(String no,Function<Map<String,Object>,T> work){Map<String,Object>p=payments.find(no);require(p!=null,"原支付记录不存在");return tx(()->{orders.lockOrder(id(p.get("orderId")),id(p.get("userId")));return work.apply(payments.lock(no));});}
 public boolean storageReady(){return db.count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='auc_credit_paypal_refund'")==1;}
 public boolean ready(){return storageReady()&&config.ready();}
 public boolean channelReady(Map<String,Object> p){return storageReady()&&p!=null&&config.credentialsReady()&&Objects.equals(config.environment(),p.get("environment"))&&Objects.equals(config.merchantId(),p.get("expectedMerchantId"));}
 public Map<String,Object> payment(String no,boolean lock){return lock?payments.lock(no):payments.find(no);}
 public boolean usable(Map<String,Object> p){return p!=null&&"completed".equals(p.get("status"))&&payments.riskEvent(p)==null;}
 public List<String> funding(long uid,boolean lock){List<String>out=new ArrayList<>();if(!storageReady())return out;for(Map<String,Object>r:db.list("SELECT p.payment_no FROM auc_paypal_payment p JOIN auc_credit_recharge r ON r.payment_no=p.payment_no WHERE r.user_id=? ORDER BY p.payment_no",uid)){String no=s(r.get("payment_no"));if(usable(payment(no,lock)))out.add(no);}return out;}
 public Map<String,Object> quote(Map<String,Object> batch,BigDecimal net){
  Map<String,Object>p=payment(s(batch.get("payment_no")),false);require(p!=null&&"USD".equals(p.get("currency"))&&m(p.get("originalAmount")).compareTo(m(batch.get("amount")))==0,"PayPal 原币种记录不一致");
  BigDecimal used=m(db.one("SELECT COALESCE(SUM(amount),0) amount FROM auc_credit_paypal_refund WHERE payment_no=?",batch.get("payment_no")).get("amount"));
  BigDecimal cumulative=m(batch.get("refunded_amount")).add(m(batch.get("refunding_amount"))).add(net);
  BigDecimal usd=cumulative.multiply(m(p.get("amount"))).divide(m(p.get("originalAmount")),2,RoundingMode.HALF_UP).subtract(used);
  require(usd.signum()>=0&&used.add(usd).compareTo(m(p.get("amount")))<=0,"退款超出原美元实付金额");
  return map("refundCurrency","USD","refundCurrencyAmount",usd,"originalCurrencyAmount",p.get("amount"));
 }
 public void reserve(long fid,Map<String,Object>batch,BigDecimal net,Map<String,Object>quote,Map<String,Object>body){
  if(net.signum()==0)return;
  Map<String,Object>fx=quote(batch,net);Object sent=body.get("refundQuote");
  if(!(sent instanceof Map)||!"USD".equals(((Map<?,?>)sent).get("refundCurrency"))||!sameAmount(fx.get("refundCurrencyAmount"),((Map<?,?>)sent).get("refundCurrencyAmount")))throw new com.ruoyi.common.exception.ServiceException("退款报价已更新，请确认原币种金额后重试",40915);
  require(m(fx.get("refundCurrencyAmount")).signum()>0,"本次退款折算不足0.01美元，请合并未消费本金申请");
  db.update("INSERT INTO auc_credit_paypal_refund(refund_id,payment_no,amount,currency,request_id) VALUES(?,?,?,'USD',?)",fid,batch.get("payment_no"),fx.get("refundCurrencyAmount"),UUID.randomUUID().toString());quote.putAll(fx);
 }
 private static boolean sameAmount(Object a,Object b){try{return m(a).compareTo(m(b))==0;}catch(RuntimeException e){return false;}}
 private static class Mismatch extends RuntimeException {Mismatch(String message){super(message);}}
 private static void check(boolean condition,String message){if(!condition)throw new Mismatch(message);}
 private static void amount(JSONObject amount,BigDecimal expected){check(amount!=null&&"USD".equals(amount.getString("currency_code"))&&sameAmount(amount.get("value"),expected),"PayPal 原币种金额不一致");}
 private void identity(Map<String,Object>p){check(channelReady(p),"PayPal 收款账户配置已变化");}
 public boolean isRecharge(String no){return storageReady()&&db.count("SELECT COUNT(*) FROM auc_credit_recharge WHERE payment_no=?",no)==1;}
 private void response(Map<String,Object> f,JSONObject r){
  String refundId=r.getString("id");check(refundId!=null&&refundId.matches("[A-Za-z0-9-]{5,100}"),"退款交易号无效");amount(r.getJSONObject("amount"),m(f.get("amount")));
  check(f.get("provider_refund_id")==null||refundId.equals(f.get("provider_refund_id")),"退款交易号不一致");
  if(r.containsKey("invoice_id"))check(("CR"+f.get("refund_id")).equals(r.getString("invoice_id")),"退款凭证不一致");
  if(r.containsKey("custom_id"))check(("CR"+f.get("refund_id")).equals(r.getString("custom_id")),"退款业务关联不一致");
  check(Arrays.asList("COMPLETED","PENDING").contains(r.getString("status")),"PayPal 退款未成功，需人工核对");
 }
 /** Remote refund IDs, currencies and cumulative amounts must all belong to our reserved requests. */
 private void remote(Map<String,Object>p,JSONObject order){
  identity(p);check(Objects.equals(p.get("providerOrderId"),order.getString("id")),"PayPal 订单不一致");
  JSONArray units=order.getJSONArray("purchase_units");check(units!=null&&units.size()==1,"PayPal 订单明细异常");JSONObject u=units.getJSONObject(0);
  check(s(p.get("paymentNo")).equals(u.getString("custom_id"))&&s(p.get("orderId")).equals(u.getString("reference_id")),"PayPal 订单关联不一致");
  check(u.getJSONObject("payee")!=null&&Objects.equals(p.get("expectedMerchantId"),u.getJSONObject("payee").getString("merchant_id")),"PayPal 收款人不一致");amount(u.getJSONObject("amount"),m(p.get("amount")));
  JSONObject pay=u.getJSONObject("payments");check(pay!=null,"PayPal 扣款记录缺失");JSONArray caps=pay.getJSONArray("captures");check(caps!=null&&caps.size()==1,"PayPal 扣款记录异常");JSONObject cap=caps.getJSONObject(0);
  check(Objects.equals(p.get("captureId"),cap.getString("id")),"PayPal 扣款号不一致");amount(cap.getJSONObject("amount"),m(p.get("amount")));
  check(Arrays.asList("COMPLETED","PARTIALLY_REFUNDED","REFUNDED").contains(cap.getString("status")),"PayPal 扣款状态异常");
  Set<String> seen=new HashSet<>();BigDecimal total=BigDecimal.ZERO,completed=BigDecimal.ZERO;JSONArray refunds=pay.getJSONArray("refunds");
  if(refunds!=null)for(Object item:refunds){check(item instanceof JSONObject,"退款明细格式异常");JSONObject refund=(JSONObject)item;String rid=refund.getString("id");check(seen.add(rid),"退款明细重复");
   Map<String,Object> f=db.one("SELECT * FROM auc_credit_paypal_refund WHERE payment_no=? AND provider_refund_id=?",p.get("paymentNo"),rid);
   if(f==null){String invoice=refund.getString("invoice_id");if(invoice==null)invoice=refund.getString("custom_id");if(invoice!=null&&invoice.matches("CR[0-9]{1,18}"))f=db.one("SELECT * FROM auc_credit_paypal_refund WHERE payment_no=? AND refund_id=? AND started_at IS NOT NULL",p.get("paymentNo"),Long.parseLong(invoice.substring(2)));}
   check(f!=null&&f.get("started_at")!=null,"检测到非本站发起的充值退款");response(f,refund);final Map<String,Object> found=f;
   locked(s(p.get("paymentNo")),current->{db.update("UPDATE auc_credit_paypal_refund SET provider_refund_id=? WHERE refund_id=? AND (provider_refund_id IS NULL OR provider_refund_id=?)",rid,found.get("refund_id"),rid);return null;});total=total.add(m(f.get("amount")));if("COMPLETED".equals(refund.getString("status")))completed=completed.add(m(f.get("amount")));
  }
  check(total.compareTo(m(p.get("amount")))<=0,"退款累计金额超出实付");
  if("REFUNDED".equals(cap.getString("status")))require(completed.compareTo(m(p.get("amount")))==0,"全额退款明细尚未同步");
  if(!"COMPLETED".equals(cap.getString("status")))require(!seen.isEmpty(),"退款明细尚未同步，请稍后查询");
  for(Map<String,Object> f:db.list("SELECT * FROM auc_credit_paypal_refund WHERE payment_no=? AND provider_refund_id IS NOT NULL",p.get("paymentNo")))require(seen.contains(s(f.get("provider_refund_id"))),"退款明细尚未同步，请稍后查询");
 }
 public void observe(String no,JSONObject order){Map<String,Object>p=payments.find(no);try{remote(p,order);}catch(Mismatch e){freeze(no,e.getMessage());return;}locked(no,current->{current.put("leaseUntil",null);payments.update(current);return null;});}
 /** Called only for a signature-verified event. It recovers identity, never credits/debits money. */
 public boolean notice(Map<String,Object>p,JSONObject refund){
  String no=s(p.get("paymentNo"));if(!isRecharge(no))return false;
  return locked(no,current->{Map<String,Object>f=db.one("SELECT * FROM auc_credit_paypal_refund WHERE payment_no=? AND provider_refund_id=?",no,refund.get("id"));
   if(f==null){String ref=refund.getString("invoice_id");if(ref==null)ref=refund.getString("custom_id");if(ref!=null&&ref.matches("CR[0-9]{1,18}"))f=db.one("SELECT * FROM auc_credit_paypal_refund WHERE payment_no=? AND refund_id=? AND started_at IS NOT NULL",no,Long.parseLong(ref.substring(2)));}
   if(f==null)return false;identity(current);response(f,refund);db.update("UPDATE auc_credit_paypal_refund SET provider_refund_id=? WHERE refund_id=? AND (provider_refund_id IS NULL OR provider_refund_id=?)",refund.get("id"),f.get("refund_id"),refund.get("id"));return true;
  });
 }
 private void freeze(String no,String message){locked(no,p->{if(!"refunded".equals(p.get("status"))){p.put("status","review");p.put("leaseUntil",null);p.put("lastError",message);payments.update(p);}return null;});}
 public void process(Map<String,Object> request,Consumer<Long> complete){
  long fid=id(request.get("id"));String no=s(request.get("payment_no"));
  try {
   Map<String,Object>p=payment(no,false);identity(p);require("completed".equals(p.get("status")),"原支付状态需要核对");
   remote(p,client.getOrder(s(p.get("providerOrderId"))));
   Map<String,Object> f=locked(no,current->{identity(current);require(usable(current),"原支付有争议或待核对通知");Map<String,Object>r=db.one("SELECT f.*,c.status credit_status FROM auc_credit_paypal_refund f JOIN auc_credit_refund c ON c.id=f.refund_id WHERE f.refund_id=? FOR UPDATE",fid);require(r!=null,"原币种退款记录缺失");if("completed".equals(r.get("credit_status")))return null;
    if(r.get("started_at")==null){db.update("UPDATE auc_credit_paypal_refund SET started_at=NOW() WHERE refund_id=?",fid);r.put("started_at",new Date());}return r;});
   if(f==null)return;
   JSONObject refund;
   if(f.get("provider_refund_id")!=null)refund=client.getRefund(s(f.get("provider_refund_id")));
   else {
    Object started=f.get("started_at");long epoch=started instanceof Date?((Date)started).getTime():((java.time.LocalDateTime)started).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
    check(System.currentTimeMillis()-epoch<=RETRY_MS,"退款安全重试时间已过，请人工核查");
    JSONObject a=new JSONObject();a.put("currency_code","USD");a.put("value",m(f.get("amount")).toPlainString());JSONObject body=new JSONObject();body.put("amount",a);body.put("invoice_id","CR"+fid);body.put("custom_id","CR"+fid);
    refund=client.refundCapture(s(p.get("captureId")),body,s(f.get("request_id")));
   }
   response(f,refund);String rid=refund.getString("id");locked(no,current->{db.update("UPDATE auc_credit_paypal_refund SET provider_refund_id=? WHERE refund_id=? AND (provider_refund_id IS NULL OR provider_refund_id=?)",rid,fid,rid);return null;});
   if("COMPLETED".equals(refund.getString("status"))){remote(p,client.getOrder(s(p.get("providerOrderId"))));locked(no,current->{identity(current);require(usable(current),"原支付状态或通知需要核对");complete.accept(fid);db.update("UPDATE auc_credit_paypal_refund SET status='completed' WHERE refund_id=?",fid);return null;});}
   else retry(fid,"PayPal 正在处理退款");
  }catch(Mismatch e){freeze(no,e.getMessage());retry(fid,"原币种退款需人工核对，余额保持冻结");}
  catch(RuntimeException e){retry(fid,"PayPal 退款结果待确认，余额保持冻结，请勿重复申请");}
 }
 private void retry(long fid,String message){db.update("UPDATE auc_credit_refund SET lease_until=NULL,next_attempt=DATE_ADD(NOW(),INTERVAL 30 SECOND),last_error=? WHERE id=? AND status='pending'",message,fid);}
}
