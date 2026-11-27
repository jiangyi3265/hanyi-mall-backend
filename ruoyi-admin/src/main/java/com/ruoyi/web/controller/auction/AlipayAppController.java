package com.ruoyi.web.controller.auction;

import java.util.HashMap;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.AlipayPaymentService;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;

@Anonymous
@RestController
@RequestMapping("/app")
public class AlipayAppController {
    @Autowired private AuctionAppService app;
    @Autowired private AlipayPaymentService alipay;
    @GetMapping("/alipay/config")
    public AjaxResult config(@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(required=false) Long orderId) {
        return AjaxResult.success(alipay.configuration(orderId==null?null:app.userId(token),orderId));
    }
    @PostMapping("/orders/{id}/alipay/create")
    public AjaxResult create(@RequestHeader("X-App-Token") String token,@PathVariable Long id) { return AjaxResult.success(alipay.create(app.userId(token),id)); }
    @GetMapping("/orders/{id}/alipay/status")
    public AjaxResult status(@RequestHeader("X-App-Token") String token,@PathVariable Long id,@RequestParam String paymentNo) {
        return AjaxResult.success(alipay.status(app.userId(token),id,paymentNo));
    }
    @PostMapping("/orders/{id}/alipay/close")
    public AjaxResult close(@RequestHeader("X-App-Token") String token,@PathVariable Long id,@RequestBody Map<String,String> body) {
        return AjaxResult.success(alipay.close(app.userId(token),id,body.get("paymentNo")));
    }
    @PostMapping(value="/alipay/notify",consumes="application/x-www-form-urlencoded",produces="text/plain;charset=UTF-8")
    public ResponseEntity<String> notify(HttpServletRequest request) {
        try {
            // Reject duplicate parameter pollution rather than verifying a different value from the one applied.
            if (request.getContentLengthLong()>65536 || request.getParameterMap().size()>100) return ResponseEntity.badRequest().body("failure");
            Map<String,String> fields=new HashMap<>(); int length=0;
            for(Map.Entry<String,String[]> e:request.getParameterMap().entrySet()) {
                if(e.getValue()==null || e.getValue().length!=1) return ResponseEntity.badRequest().body("failure");
                length+=e.getKey().length()+e.getValue()[0].length(); if(length>65536) return ResponseEntity.badRequest().body("failure");
                fields.put(e.getKey(),e.getValue()[0]);
            }
            alipay.notification(fields);
            return ResponseEntity.ok("success");
        } catch(RuntimeException e) { return ResponseEntity.status(503).body("failure"); }
    }
}
