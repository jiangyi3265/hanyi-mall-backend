package com.ruoyi.auction.service;
import java.util.*;
import java.math.BigDecimal;
import java.util.function.Supplier;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.auction.live.LiveRules.*;
/** Accounting order is always business order, then provider payment. Network calls never hold either lock. */
@Service
public class WechatPaymentService {
 @Autowired AuctionMapper orders; @Autowired LiveStore db; @Autowired WechatConfiguration config;
 @Autowired WechatGateway gateway; @Autowired WechatOrderGuard guard; @Autowired PayPalOrderGuard paypal;
 @Autowired ShouqianbaOrderGuard sqb; @Autowired(required=false) AlipayOrderGuard alipay;
 @Autowired PlatformTransactionManager transactions;
 <T>T tx(Supplier<T> action){return new TransactionTemplate(transactions).execute(s->action.get());}
 void other(long oid){require(paypal.active(oid)==null,"该订单已有PayPal付款，请先核对");sqb.requireNoPendingPayment(oid);if(alipay!=null)alipay.requireNoPendingPayment(oid);}
 String eligibility(Map<String,Object> o){
  if(!"pending_payment".equals(o.get("status")))return "订单无需付款";
  if(!"live_appraisal".equals(o.get("orderType")) || db.count(
    "SELECT COUNT(*) FROM live_entry e JOIN live_image_appraisal a ON a.entry_id=e.id "+
    "WHERE e.order_id=? AND e.user_id=? AND e.amount=? AND e.kind='image' "+
    "AND e.status='payment_due' AND a.urgency='normal'",o.get("orderId"),o.get("userId"),o.get("payAmount"))!=1)
   return "微信直付仅用于待付款的普通图文鉴宝";
  if(!Objects.equals(o.get("merchantId"),PlatformShop.merchantId(orders))){Map<String,Object> m=orders.selectMerchantById(id(o.get("merchantId")));if(m==null||!"approved".equals(m.get("status")))return "商家暂不可收款";}
  try{WechatGateway.cents(o.get("payAmount"));}catch(RuntimeException e){return "订单金额不支持微信付款";}return "";
 }
 Date deadline(Map<String,Object> o){long end=epoch(o.get("paymentDeadline"));return new Date(end>0?Math.min(end,System.currentTimeMillis()+2*60*60_000L):System.currentTimeMillis()+30*60_000L);}
 public Map<String,Object> configuration(Long uid,Long oid,String mode){
  boolean storage=guard.storageReady(),ready=storage&&config.ready(mode);Map<String,Object> out=map("ready",ready,"enabled",config.enabled,"eligible",false,"mode",mode,"message",ready?"":"微信支付尚未配置完成");
  if(oid!=null){Map<String,Object> o=orders.selectOrder(oid,uid);require(o!=null,"订单不存在或无权查看");String reason=eligibility(o);out.put("eligible",ready&&reason.isEmpty());out.put("reason",reason);if(storage){Map<String,Object> p=guard.active(oid);if(p!=null)out.put("activePayment",view(p));out.put("authorized",openid(uid)!=null);}}
  return out;
 }
 String openid(long uid){Map<String,Object> i=db.one("SELECT openid FROM auc_wechat_identity WHERE user_id=? AND appid=?",uid,config.appid);return i==null?null:String.valueOf(i.get("openid"));}
 Map<String,Object> payment(String no){WechatGateway.validNo(no);require(guard.storageReady(),"微信支付尚未初始化");Map<String,Object> p=db.one("SELECT * FROM auc_wechat_payment WHERE payment_no=?",no);require(p!=null,"支付单不存在");return p;}
 void sameMerchant(Map<String,Object> p){require(config.credentialsReady()&&config.mchid.equals(p.get("expected_mchid"))&&config.appid.equals(p.get("expected_appid")),"微信收款配置变化，请核对原付款");}
 <T>T locked(String no,java.util.function.Function<Map<String,Object>,T> fn){Map<String,Object> p=payment(no);return tx(()->{require(orders.lockOrder(id(p.get("order_id")),id(p.get("user_id")))!=null,"订单不存在");return fn.apply(db.one("SELECT * FROM auc_wechat_payment WHERE payment_no=? FOR UPDATE",no));});}
 public Map<String,Object> create(long uid,long oid,String mode,String ip){
  require(config.ready(mode)&&guard.storageReady(),"微信支付尚未配置完成");
  Map<String,Object> p=tx(()->{Map<String,Object> o=orders.lockOrder(oid,uid);require(o!=null,"订单不存在或无权查看");String why=eligibility(o);require(why.isEmpty(),why);other(oid);
   Map<String,Object> existing=guard.active(oid);if(existing!=null){sameMerchant(existing);require("pending".equals(existing.get("status")),"微信款项正在核查，请勿重新付款");require(mode.equals(existing.get("mode")),"请在原付款浏览器继续，或先关闭原付款");require(WechatGateway.cents(existing.get("amount"))==WechatGateway.cents(o.get("payAmount")),"订单金额已变化，请核查原付款");return existing;}
   String payer="JSAPI".equals(mode)?openid(uid):null;require(!"JSAPI".equals(mode)||payer!=null,"请先完成微信授权");Date end=deadline(o);require(end.after(new Date(System.currentTimeMillis()+60_000)),"订单剩余付款时间不足");
   String no="WX"+UUID.randomUUID().toString().replace("-","").substring(0,30);
   db.update("INSERT INTO auc_wechat_payment(payment_no,order_id,user_id,merchant_id,active_order_id,expected_mchid,expected_appid,amount,mode,openid,payable_until) VALUES(?,?,?,?,?,?,?,?,?,?,?)",no,oid,uid,o.get("merchantId"),oid,config.mchid,config.appid,o.get("payAmount"),mode,payer,end);return payment(no);
  });String no=p.get("payment_no").toString();
  if((p.get("prepay_token")==null||"H5".equals(mode))&&lease(no,false)){
   try{sameMerchant(p);JSONObject response=gateway.prepay(p,ip);String value=response.getString("JSAPI".equals(mode)?"prepay_id":"h5_url");require(value!=null&&!value.isBlank(),"微信付款入口尚未确认");if("H5".equals(mode))gateway.h5(value,oid);else gateway.jsapi(value);
    locked(no,row->{if("pending".equals(row.get("status")))db.update("UPDATE auc_wechat_payment SET prepay_token=?,lease_until=NULL,last_error=NULL WHERE payment_no=?",value,no);return null;});
   }catch(RuntimeException e){db.update("UPDATE auc_wechat_payment SET lease_until=NULL,last_error='付款入口未确认，请查询原订单或重试' WHERE payment_no=? AND status='pending'",no);throw new ServiceException("付款入口未确认，请查询原订单或重试");}
  }
  p=payment(no);Map<String,Object> out=view(p);if(epoch(p.get("payable_until"))<=System.currentTimeMillis())return out;if("pending".equals(p.get("status"))&&p.get("prepay_token")!=null){if("JSAPI".equals(mode))out.put("jsapi",gateway.jsapi(p.get("prepay_token").toString()));else out.put("checkoutUrl",gateway.h5(p.get("prepay_token").toString(),oid));}return out;
 }
 boolean lease(String no,boolean throttle){return locked(no,p->{long now=System.currentTimeMillis();if(!"pending".equals(p.get("status"))||epoch(p.get("lease_until"))>now)return false;if(throttle&&epoch(p.get("last_checked_at"))>now-3000)return false;db.update("UPDATE auc_wechat_payment SET lease_until=DATE_ADD(NOW(3),INTERVAL 30 SECOND) WHERE payment_no=?",no);return true;});}
 public Map<String,Object> status(long uid,long oid,String no){Map<String,Object> p=payment(no);require(id(p.get("user_id"))==uid&&id(p.get("order_id"))==oid,"支付单不存在或无权查看");return reconcile(no);}
 public Map<String,Object> reconcile(String no){Map<String,Object> p=payment(no);sameMerchant(p);if(!"pending".equals(p.get("status")))return view(p);if(lease(no,true)){try{apply(no,gateway.query(no));}catch(RuntimeException e){db.update("UPDATE auc_wechat_payment SET lease_until=NULL,last_checked_at=NOW(3),last_error='付款结果待确认，请勿重复付款' WHERE payment_no=? AND status='pending'",no);}}return view(payment(no));}
 public Map<String,Object> close(long uid,long oid,String no){Map<String,Object> p=payment(no);require(id(p.get("user_id"))==uid&&id(p.get("order_id"))==oid,"支付单不存在或无权查看");sameMerchant(p);require("pending".equals(p.get("status")),"本次付款不能关闭");if(!lease(no,false))throw new ServiceException("付款正在查询，请稍后重试");try{try{gateway.close(no);}catch(WechatGateway.ProviderFailure ignored){}try{apply(no,gateway.query(no));}catch(WechatGateway.ProviderFailure e){if(Arrays.asList("ORDER_NOT_EXIST","ORDERNOTEXIST").contains(e.code)&&epoch(p.get("payable_until"))<System.currentTimeMillis()){locked(no,row->{if("pending".equals(row.get("status"))&&epoch(row.get("payable_until"))<System.currentTimeMillis())db.update("UPDATE auc_wechat_payment SET status='closed',active_order_id=NULL,last_error=NULL WHERE payment_no=?",no);return null;});}else throw e;}}finally{db.update("UPDATE auc_wechat_payment SET lease_until=NULL WHERE payment_no=?",no);}return view(payment(no));}
 void review(String no,String reason){db.update("UPDATE auc_wechat_payment SET status='review',last_error=?,lease_until=NULL,last_checked_at=NOW(3) WHERE payment_no=?",reason,no);}
 void validate(Map<String,Object> p,JSONObject t){
  require(t!=null&&Objects.equals(p.get("payment_no"),t.getString("out_trade_no"))&&Objects.equals(p.get("expected_mchid"),t.getString("mchid"))&&Objects.equals(p.get("expected_appid"),t.getString("appid")),"微信交易关联不匹配");
  boolean paid=Arrays.asList("SUCCESS","REFUND").contains(t.getString("trade_state"));JSONObject a=t.getJSONObject("amount");
  // The provider omits optional payer/trade fields before payment. A paid receipt must include all of them.
  if(paid||a!=null)require(a!=null&&"CNY".equals(a.getString("currency"))&&a.getBigDecimal("total").intValueExact()==WechatGateway.cents(p.get("amount")),"微信金额不匹配");
  String type="H5".equals(p.get("mode"))?"MWEB":"JSAPI";if(paid||t.containsKey("trade_type"))require(type.equals(t.getString("trade_type")),"微信支付场景不匹配");
  if("JSAPI".equals(p.get("mode"))){
   JSONObject payer=t.getJSONObject("payer");
   // Unpaid/closed queries can contain an empty payer object.
   if(paid || (payer!=null&&payer.containsKey("openid"))){
    String actual=payer==null?null:payer.getString("openid");
    require(actual!=null&&!actual.isBlank()&&actual.equals(p.get("openid")),"微信付款身份不匹配");
   }
  }
 }
 void apply(String no,JSONObject t){locked(no,p->{
  try{sameMerchant(p);validate(p,t);}catch(RuntimeException e){review(no,"微信交易信息不匹配，请人工核查");return null;}
  String state=t.getString("trade_state");
  // A retried payment notification can arrive after an appraisal refund started.
  // Only the refund worker can confirm the outcome of our specific refund request.
  if(Arrays.asList("SUCCESS","REFUND").contains(state) && Arrays.asList("refunding","refunded").contains(p.get("status"))
      && p.get("provider_trade_no")!=null && p.get("provider_trade_no").equals(t.getString("transaction_id"))
      && db.count("SELECT COUNT(*) FROM auc_wechat_refund WHERE payment_no=?",no)==1)return null;
  if("SUCCESS".equals(state)){
   String trade=t.getString("transaction_id");if(trade==null||!trade.matches("[A-Za-z0-9_-]{1,64}")||(p.get("provider_trade_no")!=null&&!trade.equals(p.get("provider_trade_no")))){review(no,"微信交易号不匹配");return null;}
   if("completed".equals(p.get("status")))return null;
   Map<String,Object> o=orders.selectOrder(id(p.get("order_id")),id(p.get("user_id")));
   if(!"pending".equals(p.get("status"))||!"pending_payment".equals(o.get("status"))||WechatGateway.cents(o.get("payAmount"))!=WechatGateway.cents(p.get("amount"))||id(o.get("merchantId"))!=id(p.get("merchant_id"))){review(no,"订单状态已变化但微信已收款，请核查");return null;}
   try{other(id(p.get("order_id")));}catch(RuntimeException e){review(no,"存在其他付款渠道，请核查");return null;}
   String paid=t.getString("success_time");java.time.OffsetDateTime paidAt;try{paidAt=java.time.OffsetDateTime.parse(paid);}catch(RuntimeException e){review(no,"微信付款时间无效");return null;}
   require(orders.selectPaymentByNo(no)==null,"支付账本已存在，请核查");Map<String,Object> ledger=map("paymentNo",no,"orderId",p.get("order_id"),"userId",p.get("user_id"),"amount",p.get("amount"),"channel","wechat","status","pending");orders.insertPayment(ledger);
   require(orders.markPaymentSuccess(no,trade,"wechat verified API v3") ==1&&orders.updateOrderStatus(id(p.get("order_id")),"pending_payment","pending_shipment","paid_at",((Number)o.get("version")).intValue())==1,"付款入账冲突");
   DepositSettlement.onOrder(orders,o,"paid");
   db.update("UPDATE auc_wechat_payment SET status='completed',provider_trade_no=?,lease_until=NULL,last_checked_at=NOW(3),last_error=NULL WHERE payment_no=?",trade,no);
  }else if(Arrays.asList("CLOSED","REVOKED").contains(state)&&"pending".equals(p.get("status"))){db.update("UPDATE auc_wechat_payment SET status='closed',active_order_id=NULL,lease_until=NULL,last_error=NULL,last_checked_at=NOW(3) WHERE payment_no=?",no);}
  else if("REFUND".equals(state)){review(no,"微信交易已退款，请核对原路退款记录");}
  else if(!Arrays.asList("NOTPAY","USERPAYING","PAYERROR").contains(state)){review(no,"微信返回未知交易状态，请核查");}
  else db.update("UPDATE auc_wechat_payment SET lease_until=NULL,last_checked_at=NOW(3) WHERE payment_no=?",no);
  return null;
 });}
 public void notification(String body,String serial,String signature,String timestamp,String nonce,String signType){
  JSONObject t=gateway.notification(body,serial,signature,timestamp,nonce,signType);
  String no=t.getString("out_trade_no");Map<String,Object> p=payment(no);sameMerchant(p);validate(p,t);
  JSONObject verified=gateway.query(no);apply(no,verified);
  require(Arrays.asList("SUCCESS","REFUND").contains(verified.getString("trade_state"))
      && Arrays.asList("completed","refunding","refunded").contains(payment(no).get("status")),"微信回调结果尚未确认");
 }
 Map<String,Object> view(Map<String,Object> p){return map("paymentNo",p.get("payment_no"),"orderId",p.get("order_id"),"amount",p.get("amount"),"status",p.get("status"),"mode",p.get("mode"),"paid","completed".equals(p.get("status")),"message",p.get("last_error"));}
 @Scheduled(fixedDelay=60000,initialDelay=60000)public void reconcileDue(){if(!config.credentialsReady()||!guard.storageReady())return;for(Map<String,Object> p:db.list("SELECT payment_no,user_id,order_id,payable_until FROM auc_wechat_payment WHERE status='pending' AND (lease_until IS NULL OR lease_until<NOW()) ORDER BY COALESCE(last_checked_at,created_at) LIMIT 30")){try{String no=p.get("payment_no").toString();if(epoch(p.get("payable_until"))<System.currentTimeMillis())close(id(p.get("user_id")),id(p.get("order_id")),no);else reconcile(no);}catch(RuntimeException ignored){}}}
}
