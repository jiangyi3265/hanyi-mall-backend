package com.ruoyi.web.controller.auction;

import java.util.Map;
import com.ruoyi.auction.live.LiveGiftWallet;
import com.ruoyi.auction.live.LiveRules;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

@Anonymous
@RestController
@RequestMapping("/app/live/gift-wallet")
public class GiftWalletController {
    @Autowired LiveGiftWallet wallet;
    @Autowired AuctionAppService accounts;
    private long uid(String token){Map<String,Object> u=accounts.requireUser(token);LiveRules.require("1".equals(String.valueOf(u.get("status"))),"账号已停用");return LiveRules.id(u.get("userId"));}
    @GetMapping public AjaxResult read(@RequestHeader("X-App-Token") String token){return AjaxResult.success(wallet.read(uid(token)));}
    @PostMapping("/recharges") public AjaxResult create(@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){return AjaxResult.success(wallet.create(uid(token),b));}
    @PostMapping("/recharges/{id}/refund") public AjaxResult refund(@RequestHeader("X-App-Token") String token,@PathVariable long id,@RequestBody Map<String,Object>b){return AjaxResult.success(wallet.requestRefund(uid(token),id,b));}
}
