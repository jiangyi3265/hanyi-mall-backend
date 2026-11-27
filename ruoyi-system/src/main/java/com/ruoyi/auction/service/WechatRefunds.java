package com.ruoyi.auction.service;
import java.util.*;
import java.math.BigDecimal;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.live.LiveStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.auction.live.LiveRules.*;
/** Full refunds used by the existing appraisal/deposit workers. Same request number on every retry. */
@Service
public class WechatRefunds {
 @Autowired AuctionMapper orders; @Autowired LiveStore db; @Autowired WechatConfiguration config;
 @Autowired WechatGateway gateway; @Autowired WechatOrderGuard guard; @Autowired PlatformTransactionManager transactions;
 private <T>T locked(String no,java.util.function.Function<Map<String,Object>,T> work){
  WechatGateway.validNo(no);require(guard.storageReady(),"微信退款尚未初始化");Map<String,Object> p=db.one("SELECT * FROM auc_wechat_payment WHERE payment_no=?",no);require(p!=null,"原收款记录不存在");
  return new TransactionTemplate(transactions).execute(s->{orders.lockOrder(id(p.get("order_id")),id(p.get("user_id")));return work.apply(db.one("SELECT * FROM auc_wechat_payment WHERE payment_no=? FOR UPDATE",no));});
 }
 public boolean refundFull(String no,String request,BigDecimal amount){
  require(request!=null&&request.matches("[A-Za-z0-9_-]{1,64}"),"退款请求编号无效");
  Map<String,Object> p=locked(no,row->{
   require(config.credentialsReady()&&config.mchid.equals(row.get("expected_mchid"))&&config.appid.equals(row.get("expected_appid")),"微信收款配置变化，请核对原付款");
   require(WechatGateway.cents(amount)==WechatGateway.cents(row.get("amount")),"退款金额与原实付不一致");
   require(Arrays.asList("completed","refunding","refunded").contains(row.get("status"))&&row.get("provider_trade_no")!=null,"原收款记录不可退款");
   Map<String,Object> prior=db.one("SELECT * FROM auc_wechat_refund WHERE request_no=? FOR UPDATE",request);
   if(prior==null){require("completed".equals(row.get("status"))&&db.count("SELECT COUNT(*) FROM auc_wechat_refund WHERE payment_no=?",no)==0,"原付款已有退款申请");db.update("INSERT INTO auc_wechat_refund(request_no,payment_no,amount) VALUES(?,?,?)",request,no,amount);db.update("UPDATE auc_wechat_payment SET status='refunding' WHERE payment_no=?",no);}
   else require(no.equals(prior.get("payment_no"))&&WechatGateway.cents(prior.get("amount"))==WechatGateway.cents(amount),"退款请求关联不一致");return row;
  });
  if(db.count("SELECT COUNT(*) FROM auc_wechat_refund WHERE request_no=? AND status='completed'",request)==1)return true;
  JSONObject r=gateway.refund(p,request,amount);
  return locked(no,row->{
   JSONObject a=r.getJSONObject("amount");String rid=r.getString("refund_id");
   boolean valid=no.equals(r.getString("out_trade_no"))&&request.equals(r.getString("out_refund_no"))&&Objects.equals(row.get("provider_trade_no"),r.getString("transaction_id"))&&a!=null&&"CNY".equals(a.getString("currency"))&&a.getBigDecimal("total").intValueExact()==WechatGateway.cents(row.get("amount"))&&a.getBigDecimal("refund").intValueExact()==WechatGateway.cents(amount)&&rid!=null&&rid.matches("[A-Za-z0-9_-]{1,64}");
   Map<String,Object> f=db.one("SELECT * FROM auc_wechat_refund WHERE request_no=? FOR UPDATE",request);
   if(!valid||(f.get("provider_refund_no")!=null&&!rid.equals(f.get("provider_refund_no")))||!Arrays.asList("SUCCESS","PROCESSING").contains(r.getString("status"))){db.update("UPDATE auc_wechat_payment SET status='review',last_error='微信退款信息需人工核查' WHERE payment_no=?",no);return false;}
   if("SUCCESS".equals(r.getString("status"))){db.update("UPDATE auc_wechat_refund SET status='completed',provider_refund_no=? WHERE request_no=?",rid,request);db.update("UPDATE auc_wechat_payment SET status='refunded',active_order_id=NULL,last_error=NULL WHERE payment_no=?",no);return true;}
   db.update("UPDATE auc_wechat_refund SET provider_refund_no=? WHERE request_no=?",rid,request);return false;
  });
 }
}
