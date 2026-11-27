package com.ruoyi.auction.service;
import java.net.URI;
import java.nio.file.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.wechat.pay.java.core.RSAPublicKeyConfig;
@Component
public class WechatConfiguration {
 @Value("${auction.wechat.enabled:false}") boolean enabled;
 @Value("${auction.wechat.h5-enabled:false}") boolean h5Enabled;
 @Value("${auction.wechat.jsapi-enabled:false}") boolean jsapiEnabled;
 @Value("${auction.wechat.mchid:}") String mchid="";
 @Value("${auction.wechat.appid:}") String appid="";
 @Value("${auction.wechat.app-secret:}") String appSecret="";
 @Value("${auction.wechat.private-key-path:}") String privateKeyPath="";
 @Value("${auction.wechat.merchant-serial:}") String merchantSerial="";
 @Value("${auction.wechat.public-key-path:}") String publicKeyPath="";
 @Value("${auction.wechat.public-key-id:}") String publicKeyId="";
 @Value("${auction.wechat.api-v3-key:}") String apiV3Key="";
 @Value("${auction.wechat.site-origin:https://www.hanyipaimai.com}") String siteOrigin="https://www.hanyipaimai.com";
 private volatile RSAPublicKeyConfig cached;
 public boolean credentialsReady(){try{return mchid.matches("[0-9]{6,32}")&&appid.matches("wx[0-9a-fA-F]{16}")&&merchantSerial.matches("[0-9a-fA-F]{20,64}")&&publicKeyId.matches("PUB_KEY_ID_[0-9]+")&&apiV3Key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length==32&&Files.isRegularFile(Paths.get(privateKeyPath))&&Files.isRegularFile(Paths.get(publicKeyPath))&&origin().length()>0;}catch(RuntimeException e){return false;}}
 public boolean ready(String mode){return enabled&&credentialsReady()&&("H5".equals(mode)?h5Enabled:"JSAPI".equals(mode)&&jsapiEnabled&&!appSecret.isBlank());}
 public String origin(){URI u=URI.create(siteOrigin);if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||u.getPort()!=-1||!(u.getPath().isEmpty()||u.getPath().equals("/")))throw new IllegalArgumentException("Invalid payment site origin");return "https://"+u.getHost();}
 public String returnUrl(long id){if(id<=0)throw new IllegalArgumentException();return origin()+"/#/pages/product/order_detail?id="+id+"&payment=wechat&wechatReturn=1&returned=1";}
 public synchronized RSAPublicKeyConfig sdk(){if(!credentialsReady())throw new com.ruoyi.common.exception.ServiceException("微信支付商户配置未完成");if(cached==null)cached=new RSAPublicKeyConfig.Builder().merchantId(mchid).privateKeyFromPath(privateKeyPath).merchantSerialNumber(merchantSerial).publicKeyFromPath(publicKeyPath).publicKeyId(publicKeyId).apiV3Key(apiV3Key).build();return cached;}
}
