package com.ruoyi.web.controller.auction;

import java.util.Map;
import com.ruoyi.auction.live.CreditOrderRefundService;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/auction/admin/credit/orders")
@PreAuthorize("@ss.hasPermi('auction:manage')")
public class CreditOrderRefundController extends BaseController {
    @Autowired CreditOrderRefundService refunds;
    @Log(title="充值余额订单退款",businessType=BusinessType.UPDATE)
    @PostMapping("/{orderId}/refund")
    public AjaxResult refund(@PathVariable long orderId,@RequestBody Map<String,Object> body){
        return success(refunds.refund(orderId,body.get("reason")==null?null:body.get("reason").toString(),getUsername(),body.get("expectedAmount")));
    }
}
