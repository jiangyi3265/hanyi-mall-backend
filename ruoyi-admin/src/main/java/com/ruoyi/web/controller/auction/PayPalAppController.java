package com.ruoyi.web.controller.auction;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.auction.service.PayPalPaymentService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;

/** Browser payloads carry identifiers only; the server owns all amounts and recipient identities. */
@Anonymous
@RestController
@RequestMapping("/app")
public class PayPalAppController {
    @Autowired private AuctionAppService app;
    @Autowired private PayPalPaymentService paypal;
    @GetMapping("/paypal/config")
    public AjaxResult configuration(@RequestHeader(value="X-App-Token",required=false) String token,
                                    @RequestParam(required=false) Long orderId) {
        return AjaxResult.success(paypal.configuration(orderId==null?null:app.userId(token),orderId));
    }
    @PostMapping("/orders/{id}/paypal/quote")
    public AjaxResult quote(@RequestHeader("X-App-Token") String token,@PathVariable Long id) {
        return AjaxResult.success(paypal.quote(app.userId(token),id));
    }
    @PostMapping("/orders/{id}/paypal/create")
    public AjaxResult create(@RequestHeader("X-App-Token") String token,@PathVariable Long id,@RequestBody Map<String,String> body) {
        return AjaxResult.success(paypal.create(app.userId(token),id,body.get("paymentNo")));
    }
    @PostMapping("/orders/{id}/paypal/capture")
    public AjaxResult capture(@RequestHeader("X-App-Token") String token,@PathVariable Long id,@RequestBody Map<String,String> body) {
        return AjaxResult.success(paypal.capture(app.userId(token),id,body.get("paymentNo"),body.get("providerOrderId")));
    }
    @PostMapping("/orders/{id}/paypal/abandon")
    public AjaxResult abandon(@RequestHeader("X-App-Token") String token,@PathVariable Long id,@RequestBody Map<String,String> body) {
        return AjaxResult.success(paypal.abandon(app.userId(token),id,body.get("paymentNo")));
    }
    @GetMapping("/orders/{id}/paypal/status")
    public AjaxResult status(@RequestHeader("X-App-Token") String token,@PathVariable Long id,@RequestParam String paymentNo) {
        return AjaxResult.success(paypal.status(app.userId(token),id,paymentNo));
    }
    @PostMapping("/paypal/webhook")
    public ResponseEntity<Void> webhook(@RequestBody String payload,@RequestHeader Map<String,String> headers) {
        try {
            paypal.webhook(payload,headers);
            return ResponseEntity.noContent().build();
        } catch (com.ruoyi.common.exception.ServiceException failure) {
            return ResponseEntity.status(Integer.valueOf(401).equals(failure.getCode())?401:503).build();
        } catch (RuntimeException failure) {
            // A failed durable insert must be retried by PayPal, not acknowledged by AjaxResult's HTTP 200.
            return ResponseEntity.status(503).build();
        }
    }
}
