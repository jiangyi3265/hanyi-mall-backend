package com.ruoyi.web.controller.auction;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.GoodsTranslationService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;

@Anonymous
@RestController
@RequestMapping("/app/goods/translations")
public class GoodsTranslationController {
    @Autowired private GoodsTranslationService service;
    @GetMapping public AjaxResult translations(@RequestParam String ids){return AjaxResult.success(service.translations(ids));}
}
