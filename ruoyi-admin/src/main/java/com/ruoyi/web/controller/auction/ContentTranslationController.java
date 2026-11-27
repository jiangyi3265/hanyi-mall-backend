package com.ruoyi.web.controller.auction;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.GoodsTranslationService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;

/** Published auc_content copy (platform and merchant), shaped exactly like /app/goods/translations so one client can read both. */
@Anonymous
@RestController
@RequestMapping("/app/content/translations")
public class ContentTranslationController {
    @Autowired private GoodsTranslationService service;
    @GetMapping public AjaxResult translations(@RequestParam String ids){return AjaxResult.success(service.contentTranslations(ids));}
}
