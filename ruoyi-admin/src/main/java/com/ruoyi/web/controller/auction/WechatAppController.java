package com.ruoyi.web.controller.auction;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import javax.servlet.http.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.*;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.annotation.RateLimiter;
import com.ruoyi.common.enums.LimitType;
import com.ruoyi.common.core.domain.AjaxResult;
@Anonymous @RestController @RequestMapping("/app")
public class WechatAppController {
 @Autowired AuctionAppService app; @Autowired WechatPaymentService wechat; @Autowired WechatAuthorization authorization;
 @ModelAttribute public void noCache(HttpServletResponse response){response.setHeader("Cache-Control","no-store, private");response.setHeader("Pragma","no-cache");response.setHeader("Vary","X-App-Token, Cookie");}
 private static final String COOKIE="__Host-wechat-pay";
 private String browser(HttpServletRequest r){String value=null;if(r.getCookies()!=null)for(Cookie c:r.getCookies())if(COOKIE.equals(c.getName())){if(value!=null)throw new IllegalArgumentException();value=c.getValue();}return value;}
 private String ip(HttpServletRequest r){String value=r.getRemoteAddr();if(Arrays.asList("127.0.0.1","::1","0:0:0:0:0:0:0:1").contains(value)&&r.getHeader("X-Real-IP")!=null)value=r.getHeader("X-Real-IP");return value;}
 @GetMapping("/wechat/config") public AjaxResult config(@RequestHeader(value="X-App-Token",required=false)String token,@RequestParam(required=false)Long orderId,@RequestParam(defaultValue="H5")String mode){return AjaxResult.success(wechat.configuration(orderId==null?null:app.userId(token),orderId,mode));}
 @RateLimiter(time=60,count=12,limitType=LimitType.IP)
 @PostMapping("/orders/{id}/wechat/create") public AjaxResult create(@RequestHeader("X-App-Token")String token,@PathVariable Long id,@RequestBody Map<String,Object> body,HttpServletRequest r){return AjaxResult.success(wechat.create(app.userId(token),id,String.valueOf(body.get("mode")),ip(r)));}
 @GetMapping("/orders/{id}/wechat/status") public AjaxResult status(@RequestHeader("X-App-Token")String token,@PathVariable Long id,@RequestParam String paymentNo){return AjaxResult.success(wechat.status(app.userId(token),id,paymentNo));}
 @PostMapping("/orders/{id}/wechat/close") public AjaxResult close(@RequestHeader("X-App-Token")String token,@PathVariable Long id,@RequestBody Map<String,Object> body){return AjaxResult.success(wechat.close(app.userId(token),id,String.valueOf(body.get("paymentNo"))));}
 @RateLimiter(time=60,count=6,limitType=LimitType.IP)
 @PostMapping("/orders/{id}/wechat/authorize") public AjaxResult authorize(@RequestHeader("X-App-Token")String token,@PathVariable Long id,HttpServletResponse response){Map<String,Object> result=authorization.begin(app.userId(token),id,token);response.addHeader("Set-Cookie",COOKIE+"="+result.remove("browser")+"; Path=/; Max-Age=600; HttpOnly; Secure; SameSite=Lax");return AjaxResult.success(result);}
 @GetMapping("/wechat/oauth/callback") public ResponseEntity<?> callback(@RequestParam String state,@RequestParam(required=false)String code,HttpServletRequest request){try{return ResponseEntity.status(303).header("Location",authorization.callback(state,browser(request),code)).header("Cache-Control","no-store").header("Referrer-Policy","no-referrer").build();}catch(RuntimeException e){return ResponseEntity.badRequest().header("Cache-Control","no-store").body("微信授权已失效，请返回原订单重新发起");}}
 @PostMapping("/orders/{id}/wechat/authorize/complete") public AjaxResult complete(@RequestHeader("X-App-Token")String token,@PathVariable Long id,@RequestBody Map<String,Object> body,HttpServletRequest r,HttpServletResponse response){authorization.complete(app.userId(token),id,token,String.valueOf(body.get("state")),browser(r));response.addHeader("Set-Cookie",COOKIE+"=; Path=/; Max-Age=0; HttpOnly; Secure; SameSite=Lax");return AjaxResult.success();}
 @PostMapping(value="/wechat/notify",consumes="application/json") public ResponseEntity<?> notify(HttpServletRequest r){
  try{if(r.getContentLengthLong()>262144)return ResponseEntity.badRequest().build();for(String h:Arrays.asList("Wechatpay-Serial","Wechatpay-Signature","Wechatpay-Timestamp","Wechatpay-Nonce"))if(Collections.list(r.getHeaders(h)).size()!=1)return ResponseEntity.badRequest().build();byte[] b;try(InputStream in=r.getInputStream()){b=in.readNBytes(262145);}if(b.length>262144)return ResponseEntity.badRequest().build();
   wechat.notification(new String(b,StandardCharsets.UTF_8),r.getHeader("Wechatpay-Serial"),r.getHeader("Wechatpay-Signature"),r.getHeader("Wechatpay-Timestamp"),r.getHeader("Wechatpay-Nonce"),r.getHeader("Wechatpay-Signature-Type"));return ResponseEntity.noContent().build();
  }catch(Exception e){return ResponseEntity.status(503).body(Collections.singletonMap("code","FAIL"));}
 }
}
