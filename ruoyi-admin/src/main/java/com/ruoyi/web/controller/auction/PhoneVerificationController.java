package com.ruoyi.web.controller.auction;

import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import com.ruoyi.auction.service.*;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.utils.ip.IpUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import static com.ruoyi.auction.live.LiveRules.*;

@Anonymous @RestController @RequestMapping("/app/auth/phone")
public class PhoneVerificationController {
    @Autowired PhoneVerification phones;
    @Autowired AuctionAppService app;
    @GetMapping("/config") public AjaxResult config(){return AjaxResult.success(map("enabled",phones.enabled(),"ready",phones.ready()));}
    @PostMapping("/code") public AjaxResult send(@RequestBody Map<String,Object>b,HttpServletRequest request){phones.send(b.get("phone"),IpUtils.getIpAddr(request));return AjaxResult.success();}
    @PostMapping("/verify") public AjaxResult verify(@RequestBody Map<String,Object>b){return AjaxResult.success(map("phoneProof",phones.verify(b.get("phone"),b.get("code"))));}
    @GetMapping("/status") public AjaxResult status(@RequestHeader("X-App-Token") String token){return AjaxResult.success(app.phoneStatus(token));}
    @PostMapping("/bind") public AjaxResult bind(@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){app.verifyAccountPhone(token,b);return AjaxResult.success();}
}
