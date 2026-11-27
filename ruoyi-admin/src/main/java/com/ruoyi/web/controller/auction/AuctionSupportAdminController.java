package com.ruoyi.web.controller.auction;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.SupportService;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;

@RestController
@RequestMapping("/auction/admin/support")
@PreAuthorize("@ss.hasPermi('auction:manage')")
public class AuctionSupportAdminController extends BaseController {
    @Autowired private SupportService service;
    /** state accepts one value or a list ("waiting,human"), which is how the console builds its "needs a person" queue. */
    @GetMapping("/threads")
    public TableDataInfo threads(@RequestParam(required=false) String keyword,@RequestParam(required=false) String state) {startPage();return getDataTable(service.threads(keyword,state));}
    @GetMapping("/{userId}/messages")
    public AjaxResult messages(@PathVariable Long userId,@RequestParam(required=false) Long afterId,@RequestParam(required=false) Long beforeId) {return success(service.messages(userId,afterId,beforeId));}
    @PostMapping("/{userId}/messages")
    public AjaxResult send(@PathVariable Long userId,@RequestBody Map<String,Object> body) {return success(service.send(userId,"admin",getUsername(),body));}
    @PostMapping("/{userId}/read/{messageId}")
    public AjaxResult read(@PathVariable Long userId,@PathVariable Long messageId) {service.read(userId,"admin",messageId);return success();}
    /** Only take over the consultation the agent last saw. Older clients omit the version. */
    @PostMapping("/{userId}/takeover")
    public AjaxResult takeover(@PathVariable Long userId,@RequestParam(required=false) Integer stateVersion) {return success(service.takeover(userId,getUsername(),stateVersion));}
    /** Case closed: AI serves again, but only from the customer's next message on. */
    @PostMapping("/{userId}/resolve")
    public AjaxResult resolve(@PathVariable Long userId,@RequestParam(required=false) Integer stateVersion) {return success(service.resolve(userId,stateVersion));}
}
