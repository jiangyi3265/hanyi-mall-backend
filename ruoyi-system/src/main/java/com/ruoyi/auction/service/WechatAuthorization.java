package com.ruoyi.auction.service;
import java.util.*;
import java.security.*;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import static com.ruoyi.auction.live.LiveRules.*;
@Service
public class WechatAuthorization {
 @Autowired WechatPaymentService payments; @Autowired WechatGateway gateway; @Autowired WechatConfiguration config;
 static String random(){byte[] b=new byte[32];new SecureRandom().nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
 static String hash(String value){try{byte[] bytes=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format("%02x",b));return s.toString();}catch(Exception e){throw new IllegalArgumentException("Invalid authorization");}}
 static void valid(String s){require(s!=null&&s.matches("[A-Za-z0-9_-]{43}"),"微信授权已失效，请重新发起");}
 public Map<String,Object> begin(long uid,long oid,String token){
  require(Boolean.TRUE.equals(payments.configuration(uid,oid,"JSAPI").get("eligible")),"微信支付暂不可用");
  String state=random(),browser=random();
  payments.db.update("DELETE FROM auc_wechat_oauth WHERE expires_at<NOW()");
  payments.db.update("INSERT INTO auc_wechat_oauth(state_hash,browser_hash,token_hash,user_id,order_id,appid,expires_at) VALUES(?,?,?,?,?,?,DATE_ADD(NOW(),INTERVAL 10 MINUTE))",hash(state),hash(browser),hash(token),uid,oid,config.appid);
  return map("browser",browser,"url","https://open.weixin.qq.com/connect/oauth2/authorize?appid="+WechatGateway.encode(config.appid)+"&redirect_uri="+WechatGateway.encode(config.origin()+"/app/wechat/oauth/callback")+"&response_type=code&scope=snsapi_base&state="+state+"#wechat_redirect");
 }
 public String callback(String state,String browser,String code){
  valid(state);valid(browser);require(config.ready("JSAPI")&&payments.guard.storageReady(),"微信授权暂不可用");
  Map<String,Object> row=payments.tx(()->{Map<String,Object> r=payments.db.one("SELECT * FROM auc_wechat_oauth WHERE state_hash=? AND browser_hash=? AND expires_at>NOW() AND used=0 FOR UPDATE",hash(state),hash(browser));require(r!=null&&config.appid.equals(r.get("appid")),"微信授权已失效，请重新发起");payments.db.update("UPDATE auc_wechat_oauth SET used=1 WHERE state_hash=?",hash(state));return r;});
  String target=config.returnUrl(id(row.get("order_id")));
  try{String openid=gateway.openid(code);payments.db.update("UPDATE auc_wechat_oauth SET openid=? WHERE state_hash=? AND used=1",openid,hash(state));return target+"&wechatAuth="+state;}
  catch(RuntimeException e){return target+"&wechatAuthError=1";}
 }
 public void complete(long uid,long oid,String token,String state,String browser){
  valid(state);valid(browser);require(config.ready("JSAPI")&&payments.guard.storageReady(),"微信授权暂不可用");
  payments.tx(()->{Map<String,Object> row=payments.db.one("SELECT * FROM auc_wechat_oauth WHERE state_hash=? AND browser_hash=? AND token_hash=? AND user_id=? AND order_id=? AND appid=? AND expires_at>NOW() AND used=1 FOR UPDATE",hash(state),hash(browser),hash(token),uid,oid,config.appid);require(row!=null&&row.get("openid")!=null,"登录状态或微信授权已变化，请重新发起");
   payments.db.update("INSERT INTO auc_wechat_identity(user_id,appid,openid) VALUES(?,?,?) ON DUPLICATE KEY UPDATE openid=VALUES(openid)",uid,config.appid,row.get("openid"));payments.db.update("UPDATE auc_wechat_oauth SET used=2,openid=NULL WHERE state_hash=?",hash(state));return null;});
 }
}
