package com.ruoyi.web.controller.auction;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.SupportAiService;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;

/** AI 问答的运营开关与用量。部署开关（auction.support.ai.enabled）只读展示，运营在这里能改的是数据库配置行。 */
@RestController
@RequestMapping("/auction/admin/support/ai")
@PreAuthorize("@ss.hasPermi('auction:manage')")
public class SupportAiAdminController extends BaseController {
    @Autowired private SupportAiService service;
    @GetMapping("/config")
    public AjaxResult config() { return success(service.adminConfig()); }
    @Log(title="AI 问答设置",businessType=BusinessType.UPDATE)
    @PutMapping("/config")
    public AjaxResult save(@RequestBody Map<String,Object> body) { return success(service.saveConfig(body)); }
    @GetMapping("/usage")
    public AjaxResult usage(@RequestParam(required=false) Integer days) { return success(service.usage(days)); }
}
