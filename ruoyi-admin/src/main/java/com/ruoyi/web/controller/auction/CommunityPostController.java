package com.ruoyi.web.controller.auction;

import com.ruoyi.auction.service.CommunityPostService;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
public class CommunityPostController {
    @Autowired private CommunityPostService service;

    @DeleteMapping("/auction/admin/posts/{id}")
    @PreAuthorize("@ss.hasPermi('auction:manage')")
    @Log(title="删除发现动态",businessType=BusinessType.DELETE)
    public AjaxResult deleteByAdmin(@PathVariable Long id) {
        service.deleteByAdmin(id);
        return AjaxResult.success();
    }
}
