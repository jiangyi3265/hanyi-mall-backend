package com.ruoyi.web.controller.auction;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.PlatformPosterService;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;

@RestController
@RequestMapping("/auction/admin/posters")
@PreAuthorize("@ss.hasPermi('auction:manage')")
public class PlatformPosterAdminController extends BaseController {
    @Autowired private PlatformPosterService service;
    @GetMapping("/{scope}")
    public AjaxResult read(@PathVariable String scope) { return success(service.read(scope)); }
    @Log(title="平台二维码海报",businessType=BusinessType.UPDATE)
    @PutMapping("/{scope}")
    public AjaxResult save(@PathVariable String scope,@RequestBody Map<String,Object> body) {
        return success(service.save(scope,body,getUsername()));
    }
}
