package com.ruoyi.web.controller.auction;
import java.io.*;
import java.util.Collections;
import javax.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.ShouqianbaPaymentService;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
@Anonymous
@RestController
@RequestMapping("/app")
public class ShouqianbaAppController {
    @Autowired private AuctionAppService app;
    @Autowired private ShouqianbaPaymentService sqb;
    @GetMapping("/sqb/config") public AjaxResult config(@RequestHeader(value="X-App-Token",required=false)String token,@RequestParam(required=false)Long orderId){return AjaxResult.success(sqb.configuration(orderId==null?null:app.userId(token),orderId));}
    @PostMapping("/orders/{id}/sqb/create") public AjaxResult create(@RequestHeader("X-App-Token")String token,@PathVariable Long id){return AjaxResult.success(sqb.create(app.userId(token),id));}
    @GetMapping("/orders/{id}/sqb/status") public AjaxResult status(@RequestHeader("X-App-Token")String token,@PathVariable Long id,@RequestParam String paymentNo){return AjaxResult.success(sqb.status(app.userId(token),id,paymentNo));}
    @PostMapping(value="/shouqianba/notify",consumes="application/json",produces="text/plain;charset=UTF-8")
    public ResponseEntity<String> notify(HttpServletRequest request){
        try {
            if(request.getContentLengthLong()>262144||Collections.list(request.getHeaders("Authorization")).size()!=1)return ResponseEntity.badRequest().body("failure");
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] bytes=new byte[4096];int n;
            try(InputStream in=request.getInputStream()){while((n=in.read(bytes))!=-1){out.write(bytes,0,n);if(out.size()>262144)return ResponseEntity.badRequest().body("failure");}}
            sqb.notification(out.toByteArray(),request.getHeader("Authorization"));return ResponseEntity.ok("success");
        }catch(Exception e){return ResponseEntity.status(503).body("failure");}
    }
}
