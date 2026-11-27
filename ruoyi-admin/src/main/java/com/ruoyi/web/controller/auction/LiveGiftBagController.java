package com.ruoyi.web.controller.auction;

import java.util.Map;
import java.util.function.Supplier;
import com.ruoyi.auction.live.LiveGiftBag;
import com.ruoyi.auction.live.LiveRules;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

@Anonymous @RestController @RequestMapping("/app/live/gift-bag")
public class LiveGiftBagController {
    @Autowired LiveGiftBag bag;
    @Autowired AuctionAppService accounts;
    private long uid(String token){Map<String,Object>u=accounts.requireUser(token);LiveRules.require("1".equals(String.valueOf(u.get("status"))),"账号已停用");return LiveRules.id(u.get("userId"));}
    @GetMapping public AjaxResult read(@RequestHeader("X-App-Token")String token,@RequestParam long roomId){return AjaxResult.success(bag.read(uid(token),roomId));}
    @GetMapping("/actions/{key}") public AjaxResult result(@RequestHeader("X-App-Token")String token,@PathVariable String key){return AjaxResult.success(bag.result(uid(token),key));}
    // 409 is a definitive, rolled-back business rejection. Network/500 failures remain uncertain.
    private AjaxResult mutate(Supplier<Map<String,Object>> task){try{return AjaxResult.success(task.get());}catch(ServiceException e){return AjaxResult.error(409,e.getMessage());}}
    @PostMapping("/rooms/{rid}/purchase") public AjaxResult purchase(@RequestHeader("X-App-Token")String token,@PathVariable long rid,@RequestBody Map<String,Object>b){long uid=uid(token);return mutate(()->bag.purchase(uid,rid,b));}
    @PostMapping("/rooms/{rid}/send") public AjaxResult send(@RequestHeader("X-App-Token")String token,@PathVariable long rid,@RequestBody Map<String,Object>b){long uid=uid(token);return mutate(()->bag.send(uid,rid,b));}
}
