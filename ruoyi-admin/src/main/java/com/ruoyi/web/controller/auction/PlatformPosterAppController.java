package com.ruoyi.web.controller.auction;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import com.ruoyi.auction.service.PlatformPosterService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.annotation.RateLimiter;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.LimitType;

@Anonymous
@RestController
@RequestMapping("/app/posters")
public class PlatformPosterAppController {
    @Autowired private PlatformPosterService service;
    @GetMapping("/{scope}")
    public AjaxResult read(@PathVariable String scope) { return AjaxResult.success(service.read(scope)); }
    @PostMapping("/home/image")
    @RateLimiter(time=60,count=20,limitType=LimitType.IP)
    public AjaxResult export(@RequestParam("file") MultipartFile file) throws Exception {
        AjaxResult result=AjaxResult.success();
        result.put("fileName",ShopPosterImageStore.saveHome(file));
        return result;
    }
}
