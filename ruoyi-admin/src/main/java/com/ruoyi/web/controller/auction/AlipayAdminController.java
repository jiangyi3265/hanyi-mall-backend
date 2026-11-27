package com.ruoyi.web.controller.auction;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.AlipayPaymentService;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;

@RestController
@RequestMapping("/auction/admin/alipay")
@PreAuthorize("@ss.hasPermi('auction:manage')")
public class AlipayAdminController extends BaseController {
    @Autowired private AlipayPaymentService alipay;
    @GetMapping("/config") public AjaxResult config() { return success(alipay.configuration(null,null)); }
    @GetMapping("/payments") public TableDataInfo list(@RequestParam(required=false) String status,@RequestParam(required=false) String keyword) {
        if(!alipay.available()) return getDataTable(Collections.emptyList());
        Map<String,Object> query=new HashMap<>();query.put("status",status);query.put("keyword",keyword);
        startPage();return getDataTable(alipay.list(query));
    }
    @GetMapping("/payments/{no}") public AjaxResult detail(@PathVariable String no) { return success(alipay.detail(no)); }
    @PostMapping("/payments/{no}/reconcile") public AjaxResult reconcile(@PathVariable String no) { return success(alipay.reconcile(no)); }
}
