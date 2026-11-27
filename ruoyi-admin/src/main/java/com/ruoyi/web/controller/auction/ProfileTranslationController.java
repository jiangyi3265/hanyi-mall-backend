package com.ruoyi.web.controller.auction;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.GoodsTranslationService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;

/** Artist profiles, shops, community posts and their comments, shaped exactly like /app/goods/translations so one client can read all of them. */
@Anonymous
@RestController
@RequestMapping("/app")
public class ProfileTranslationController {
    @Autowired private GoodsTranslationService service;
    @GetMapping("/artists/translations") public AjaxResult artists(@RequestParam String ids){return AjaxResult.success(service.artistTranslations(ids));}
    @GetMapping("/merchants/translations") public AjaxResult merchants(@RequestParam String ids){return AjaxResult.success(service.merchantTranslations(ids));}
    @GetMapping("/posts/translations") public AjaxResult posts(@RequestParam String ids){return AjaxResult.success(service.postTranslations(ids));}
    @GetMapping("/comments/translations") public AjaxResult comments(@RequestParam String ids){return AjaxResult.success(service.commentTranslations(ids));}
}
