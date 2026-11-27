package com.ruoyi.web.controller.auction;

import com.ruoyi.auction.service.WechatStaffNotices;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import java.util.Map;
import javax.servlet.http.HttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/auction/admin/live/staff-notices")
@PreAuthorize("@ss.hasPermi('auction:live:manage')")
public class WechatStaffAdminController extends BaseController {
    private final WechatStaffNotices notices;
    public WechatStaffAdminController(WechatStaffNotices notices) { this.notices=notices; }

    @ModelAttribute
    public void privateResponse(HttpServletResponse response) { response.setHeader("Cache-Control","private, no-store"); }

    @GetMapping("/templates")
    public AjaxResult templates() { return success(notices.catalog()); }

    @GetMapping("/{role}")
    public AjaxResult status(@PathVariable String role) { return success(notices.status(role)); }

    @PostMapping("/{role}/tickets")
    public AjaxResult issue(@PathVariable String role) { return success(notices.issue(role,getUserId())); }

    @GetMapping("/{role}/tickets/{id}")
    public AjaxResult poll(@PathVariable String role,@PathVariable String id) {
        return success(java.util.Map.of("state",notices.poll(role,id,getUserId())));
    }

    @DeleteMapping("/{role}")
    public AjaxResult remove(@PathVariable String role,@RequestParam long revision,
            @RequestParam(required=false) String memberId,@RequestParam(required=false) String bindingRevision) {
        notices.remove(role,revision,getUserId(),memberId,bindingRevision);
        return success();
    }

    @PostMapping("/{role}/test")
    public AjaxResult test(@PathVariable String role,@RequestBody(required=false) Map<String,String> expected) {
        notices.test(role,expected);
        return success();
    }
}
