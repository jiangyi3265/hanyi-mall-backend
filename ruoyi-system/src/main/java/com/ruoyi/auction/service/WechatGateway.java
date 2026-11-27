package com.ruoyi.auction.service;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.net.*;
import java.io.*;
import java.time.*;
import java.util.*;
import com.alibaba.fastjson2.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.wechat.pay.java.core.http.*;
import com.wechat.pay.java.core.notification.*;
@Component
public class WechatGateway {
 @Autowired WechatConfiguration config;
 public static final class ProviderFailure extends RuntimeException {public final String code;ProviderFailure(String code){super("微信支付请求未完成，请查询原订单");this.code=code;}}
 JSONObject call(String method,String path,JSONObject body){
  HttpRequest.Builder b=new HttpRequest.Builder().url("https://api.mch.weixin.qq.com"+path).httpMethod(HttpMethod.valueOf(method)).addHeader("Accept","application/json").addHeader("Wechatpay-Serial",config.publicKeyId);
  if(body!=null)b.body(new JsonRequestBody.Builder().body(body.toJSONString()).build());
  try{Object value=new DefaultHttpClientBuilder().config(config.sdk()).connectTimeoutMs(5000).readTimeoutMs(10000).writeTimeoutMs(10000).disableRetryOnConnectionFailure().build().execute(b.build(),Object.class).getServiceResponse();return value==null?new JSONObject():JSON.parseObject(JSON.toJSONString(value));}
  catch(com.wechat.pay.java.core.exception.ServiceException e){throw new ProviderFailure(e.getErrorCode());}
  catch(RuntimeException e){throw new ProviderFailure("UNCERTAIN");}
 }
 public JSONObject prepay(Map<String,Object> p,String ip){
  JSONObject amount=JSONObject.of("total",cents(p.get("amount")),"currency","CNY");
  JSONObject b=JSONObject.of("appid",p.get("expected_appid"),"mchid",p.get("expected_mchid"),"description","翰艺订单 "+p.get("order_id"),"out_trade_no",p.get("payment_no"),"amount",amount,"notify_url",config.origin()+"/app/wechat/notify","time_expire",Instant.ofEpochMilli(com.ruoyi.auction.live.LiveRules.epoch(p.get("payable_until"))).atOffset(ZoneOffset.ofHours(8)).toString());
  if("JSAPI".equals(p.get("mode")))b.put("payer",JSONObject.of("openid",p.get("openid")));
  else{if(ip==null||!ip.matches("[0-9a-fA-F:.]{3,45}"))throw new IllegalArgumentException("Invalid payer IP");b.put("scene_info",JSONObject.of("payer_client_ip",ip,"h5_info",JSONObject.of("type","Wap","app_name","翰艺拍卖","app_url",config.origin())));}
  return call("POST","/v3/pay/transactions/"+("JSAPI".equals(p.get("mode"))?"jsapi":"h5"),b);
 }
 public JSONObject query(String no){validNo(no);return call("GET","/v3/pay/transactions/out-trade-no/"+no+"?mchid="+config.mchid,null);}
 public void close(String no){validNo(no);call("POST","/v3/pay/transactions/out-trade-no/"+no+"/close",JSONObject.of("mchid",config.mchid));}
 public JSONObject refund(Map<String,Object> p,String requestNo,BigDecimal amount){
  if(!requestNo.matches("[A-Za-z0-9_-]{1,64}"))throw new IllegalArgumentException("Invalid refund number");
  try{return call("GET","/v3/refund/domestic/refunds/"+requestNo,null);}catch(ProviderFailure e){if(!"RESOURCE_NOT_EXISTS".equals(e.code))throw e;}
  return call("POST","/v3/refund/domestic/refunds",JSONObject.of("out_trade_no",p.get("payment_no"),"out_refund_no",requestNo,"reason","订单原路退款","amount",JSONObject.of("refund",cents(amount),"total",cents(p.get("amount")),"currency","CNY")));
 }
 public JSONObject notification(String raw,String serial,String signature,String timestamp,String nonce,String signType){
  long seconds;try{seconds=Long.parseLong(timestamp);}catch(Exception e){throw new IllegalArgumentException("Invalid timestamp");}
  if(Math.abs(Instant.now().getEpochSecond()-seconds)>300)throw new IllegalArgumentException("Expired notification");
  RequestParam p=new RequestParam.Builder().serialNumber(serial).signature(signature).timestamp(timestamp).nonce(nonce).signType(signType).body(raw).build();
  Map<?,?> value=new NotificationParser(config.sdk()).parse(p,Map.class);
  return JSON.parseObject(JSON.toJSONString(value));
 }
 public JSONObject jsapi(String prepay){if(prepay==null||!prepay.matches("[A-Za-z0-9_=-]{1,256}"))throw new IllegalArgumentException("Invalid prepay id");String time=String.valueOf(Instant.now().getEpochSecond()),nonce=UUID.randomUUID().toString().replace("-",""),pkg="prepay_id="+prepay;
  return JSONObject.of("appId",config.appid,"timeStamp",time,"nonceStr",nonce,"package",pkg,"signType","RSA","paySign",config.sdk().createSigner().sign(config.appid+"\n"+time+"\n"+nonce+"\n"+pkg+"\n").getSign());}
 public String h5(String value,long oid){URI u=URI.create(value);if(!"https".equals(u.getScheme())||!"wx.tenpay.com".equals(u.getHost())||u.getPort()!=-1||u.getUserInfo()!=null||u.getFragment()!=null||!"/cgi-bin/mmpayweb-bin/checkmweb".equals(u.getPath())||u.getRawQuery()==null||!u.getRawQuery().matches("[A-Za-z0-9_%=&.-]+")||Arrays.stream(u.getRawQuery().split("&")).anyMatch(q->URLDecoder.decode(q.split("=",2)[0],StandardCharsets.UTF_8).equalsIgnoreCase("redirect_url")))throw new IllegalArgumentException("Invalid WeChat cashier URL");return value+"&redirect_url="+encode(config.returnUrl(oid));}
 public String openid(String code){
  return exchangeOpenid(config.appid,config.appSecret,code);
 }
 static String exchangeOpenid(String appId,String appSecret,String code){
  if(code==null||!code.matches("[A-Za-z0-9_-]{1,256}"))throw new IllegalArgumentException("Invalid OAuth code");
  // Fixed HTTPS endpoint, no redirects and no logging of its secret-bearing URL.
  try{HttpURLConnection c=(HttpURLConnection)new URL("https://api.weixin.qq.com/sns/oauth2/access_token?appid="+encode(appId)+"&secret="+encode(appSecret)+"&code="+encode(code)+"&grant_type=authorization_code").openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(10000);try{if(c.getResponseCode()!=200)throw new IOException();try(InputStream in=c.getInputStream()){byte[] bytes=in.readNBytes(65537);if(bytes.length>65536)throw new IOException();JSONObject j=JSON.parseObject(new String(bytes,StandardCharsets.UTF_8));String id=j.getString("openid");if(j.containsKey("errcode")||id==null||!id.matches("[A-Za-z0-9_-]{10,128}"))throw new IOException();return id;}}finally{c.disconnect();}}
  catch(Exception e){throw new ProviderFailure("OAUTH_FAILED");}
 }
 public static int cents(Object v){try{int n=new BigDecimal(v.toString()).movePointRight(2).intValueExact();if(n<=0)throw new ArithmeticException();return n;}catch(RuntimeException e){throw new IllegalArgumentException("Invalid payment amount");}}
 static void validNo(String no){if(no==null||!no.matches("WX[a-f0-9]{30}"))throw new IllegalArgumentException("Invalid payment number");}
 public static String encode(String s){return URLEncoder.encode(s,StandardCharsets.UTF_8);}
}
