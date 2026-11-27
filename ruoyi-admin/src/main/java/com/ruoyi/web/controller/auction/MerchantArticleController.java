package com.ruoyi.web.controller.auction;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.MerchantArticles;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;

@Anonymous
@RestController
@RequestMapping("/app/merchant/articles")
public class MerchantArticleController
{
    @Autowired private MerchantArticles service;
    @GetMapping
    public AjaxResult list(@RequestHeader(value="X-App-Token",required=false) String token,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="1") int page)
    { return AjaxResult.success(service.list(token,status,page)); }
    @GetMapping("/{id}")
    public AjaxResult detail(@RequestHeader(value="X-App-Token",required=false) String token,@PathVariable Long id)
    { return AjaxResult.success(service.detail(token,id)); }
    @PostMapping
    public AjaxResult create(@RequestHeader(value="X-App-Token",required=false) String token,@RequestBody Map<String,Object> body)
    { return AjaxResult.success(service.submit(token,null,body)); }
    @PutMapping("/{id}")
    public AjaxResult resubmit(@RequestHeader(value="X-App-Token",required=false) String token,@PathVariable Long id,@RequestBody Map<String,Object> body)
    { return AjaxResult.success(service.submit(token,id,body)); }
}
