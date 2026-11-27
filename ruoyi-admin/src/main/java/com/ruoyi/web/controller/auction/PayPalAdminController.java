package com.ruoyi.web.controller.auction;

import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.PayPalPaymentService;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;

@RestController
@RequestMapping("/auction/admin/paypal/payments")
@PreAuthorize("@ss.hasPermi('auction:manage')")
public class PayPalAdminController extends BaseController {
    @Autowired private PayPalPaymentService paypal;
    @GetMapping
    public TableDataInfo list(@RequestParam(required=false) String status,@RequestParam(required=false) String keyword) {
        if (!paypal.available()) return getDataTable(java.util.Collections.emptyList());
        Map<String,Object> query=new HashMap<>(); query.put("status",status); query.put("keyword",keyword);
        startPage(); return getDataTable(paypal.list(query));
    }
    @GetMapping("/{paymentNo}")
    public AjaxResult detail(@PathVariable String paymentNo) { return success(paypal.detail(paymentNo)); }
    @PostMapping("/{paymentNo}/reconcile")
    public AjaxResult reconcile(@PathVariable String paymentNo) { return success(paypal.reconcile(paymentNo)); }
    @Log(title="PayPal官方订单原路退款",businessType=BusinessType.UPDATE)
    @PostMapping("/{paymentNo}/refund")
    public AjaxResult refund(@PathVariable String paymentNo,@RequestBody Map<String,String> body) {
        return success(paypal.refund(paymentNo,body.get("reason"),getUsername()));
    }
}
