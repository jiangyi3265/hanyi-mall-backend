package com.ruoyi.web.controller.auction;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.ruoyi.auction.service.AuctionAdminService;
import com.ruoyi.auction.service.Kuaidi100Service;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;

/** 拍卖商城运营后台。 */
@RestController
@RequestMapping("/auction/admin")
@PreAuthorize("@ss.hasPermi('auction:manage')")
public class AuctionAdminController extends BaseController
{
    @Autowired
    private AuctionAdminService service;

    @Autowired
    private Kuaidi100Service kuaidi100;

    @Autowired private com.ruoyi.auction.service.AuctionAppService appService;

    @GetMapping("/platform-shop/withdrawal-quote")
    public AjaxResult officialWithdrawalQuote(@RequestParam String amount) {
        return success(service.withdrawalQuote(amount));
    }

    @PostMapping("/platform-shop/withdrawals")
    @Log(title="申请官方店货款提现",businessType=BusinessType.INSERT,isSaveRequestData=false,isSaveResponseData=false)
    public AjaxResult officialWithdrawal(@RequestBody Map<String,Object> body) {
        return success(appService.requestOfficialWithdrawal(body));
    }

    @PutMapping("/shop-bond")
    @Log(title="店铺保证金设置",businessType=BusinessType.UPDATE)
    public AjaxResult shopBond(@RequestBody Map<String,Object> body){service.changeShopBond(body,getUsername());return success();}

    @GetMapping("/platform-shop")
    public AjaxResult platformShop() { return success(service.platformShop()); }
    @Log(title="官方店铺资料",businessType=BusinessType.UPDATE)
    @PutMapping("/platform-shop")
    public AjaxResult updatePlatformShop(@RequestBody Map<String,Object> body) { return success(service.updatePlatformShop(body)); }
    @GetMapping("/auction-goods")
    public TableDataInfo auctionGoods(@RequestParam(required=false) String keyword,@RequestParam(defaultValue="false") boolean platformShop) {
        startPage();return getDataTable(service.auctionGoods(keyword,platformShop));
    }
    @GetMapping("/video-goods")
    public AjaxResult videoGoods(@RequestParam(required=false) String keyword) { return success(service.videoGoods(keyword)); }

    @GetMapping("/auction-create-options")
    public AjaxResult auctionCreateOptions() { return success(service.auctionCreateOptions()); }

    @GetMapping("/dashboard")
    public AjaxResult dashboard()
    {
        return success(service.dashboard());
    }

    @GetMapping("/meta")
    public AjaxResult metadata()
    {
        return success(service.metadata());
    }

    @GetMapping("/{resource}/list")
    public TableDataInfo list(@PathVariable String resource,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue="false") boolean platformShop)
    {
        Map<String, Object> filters = new HashMap<String, Object>();
        filters.put("keyword", keyword);
        filters.put("status", status);
        filters.put("type", type);
        filters.put("platformShop",platformShop);
        startPage();
        List<Map<String, Object>> rows = service.list(resource, filters);
        return getDataTable(rows);
    }

    @GetMapping("/{resource}/{id}")
    public AjaxResult get(@PathVariable String resource, @PathVariable Long id)
    {
        return success(service.get(resource, id));
    }

    @GetMapping("/orders/{id}/logistics")
    public AjaxResult orderLogistics(@PathVariable Long id,
            @RequestParam(defaultValue = "false") boolean refresh,
            @RequestParam(defaultValue = "false") boolean platformShop)
    {
        return success(service.orderLogistics(id, refresh, platformShop));
    }

    @Log(title = "拍卖商城", businessType = BusinessType.INSERT)
    @PostMapping("/{resource}")
    public AjaxResult create(@PathVariable String resource, @RequestBody Map<String, Object> body)
    {
        return success(service.create(resource, body));
    }

    @Log(title = "拍卖商城", businessType = BusinessType.UPDATE)
    @PutMapping("/{resource}/{id}")
    public AjaxResult update(@PathVariable String resource, @PathVariable Long id,
            @RequestBody Map<String, Object> body)
    {
        service.update(resource, id, body);
        return success();
    }

    @Log(title = "拍卖商城业务动作", businessType = BusinessType.UPDATE,
            excludeParamNames = { "newPassword", "confirmPassword" })
    @PostMapping("/{resource}/{id}/action")
    public AjaxResult action(@PathVariable String resource, @PathVariable Long id,
            @RequestBody Map<String, Object> body)
    {
        service.action(resource, id, body, getUsername());
        if ("orders".equals(resource) && "ship".equals(String.valueOf(body.get("action"))))
        {
            kuaidi100.trigger(id);
        }
        return success();
    }

    @Log(title = "拍卖商城", businessType = BusinessType.DELETE)
    @DeleteMapping("/{resource}/{id}")
    public AjaxResult remove(@PathVariable String resource, @PathVariable Long id)
    {
        service.remove(resource, id);
        return success();
    }
}
