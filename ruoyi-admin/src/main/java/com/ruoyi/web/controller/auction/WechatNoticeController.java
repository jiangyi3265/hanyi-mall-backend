package com.ruoyi.web.controller.auction;

import java.util.Map;
import javax.servlet.http.HttpServletResponse;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.auction.service.WechatNoticeBinding;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.annotation.RateLimiter;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.LimitType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Anonymous
@RestController
@RequestMapping("/app/wechat/notices")
public class WechatNoticeController {
    private static final String COOKIE = "__Host-wechat-notice";
    private final WechatNoticeBinding binding;
    private final AuctionAppService app;

    public WechatNoticeController(WechatNoticeBinding binding, AuctionAppService app) {
        this.binding = binding;
        this.app = app;
    }

    @ModelAttribute
    public void privateResponse(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store, private");
        response.setHeader("Referrer-Policy", "no-referrer");
    }

    @GetMapping
    public AjaxResult status(@RequestHeader("X-App-Token") String token) {
        return AjaxResult.success(binding.status(app.userId(token)));
    }

    private static final String STAFF_RETURN = "__Host-notice-staff";

    @PostMapping("/bind")
    @RateLimiter(time=60,count=8,limitType=LimitType.IP)
    public AjaxResult begin(@RequestHeader("X-App-Token") String token, @RequestParam(defaultValue="false") boolean staff, HttpServletResponse response) {
        Map<String,String> result = binding.begin(app.userId(token), token);
        response.addHeader("Set-Cookie", STAFF_RETURN+"="+(staff ? result.get("browser") : "")+"; Path=/; Max-Age="+(staff ? 600 : 0)+"; Secure; HttpOnly; SameSite=Lax");
        cookie(response, result.get("browser"), 600);
        return AjaxResult.success(Map.of("url", result.get("url")));
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> callback(@RequestParam(required=false) String state, @RequestParam(required=false) String code,
            @CookieValue(value=COOKIE,required=false) String browser,
            @CookieValue(value=STAFF_RETURN,required=false) String staffBrowser) {
        String result;
        try {
            binding.callback(state, browser, code);
            result = "noticeAuth=" + state;
        } catch (RuntimeException e) {
            result = "noticeFailed=1";
        }
        String page = browser != null && browser.equals(staffBrowser) ? "pages/my/staff-notice" : "pages/diy/diy_my";
        return ResponseEntity.status(303).header("Location", "/#/" + page + "?" + result).build();
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.ruoyi.auction.service.WechatStaffNotices staffNotices;

    @PostMapping("/staff/check")
    public AjaxResult check(@RequestHeader(value="X-App-Token",defaultValue="") String token,@RequestBody Map<String,String> body) {
        app.userId(token);
        staffNotices.check(body.get("ticket"));
        return AjaxResult.success();
    }

    @PostMapping("/staff/claim")
    public AjaxResult claim(@RequestHeader(value="X-App-Token",defaultValue="") String token,@RequestBody Map<String,String> body) {
        long member=app.userId(token);
        String role=staffNotices.claim(body.get("ticket"),member);
        return AjaxResult.success(Map.of("role",role,"subscription",staffNotices.subscription(member)));
    }

    @PostMapping("/complete")
    public AjaxResult complete(@RequestHeader("X-App-Token") String token, @RequestBody Map<String,String> body,
            @CookieValue(value=COOKIE,required=false) String browser, HttpServletResponse response) {
        binding.complete(app.userId(token), token, body.get("state"), browser);
        cookie(response, "", 0);
        return AjaxResult.success();
    }

    @DeleteMapping("/binding")
    public AjaxResult unbind(@RequestHeader("X-App-Token") String token,
            @RequestParam(required=false) String bindingRevision, HttpServletResponse response) {
        binding.unbind(app.userId(token), bindingRevision);
        cookie(response, "", 0);
        return AjaxResult.success();
    }

    private void cookie(HttpServletResponse response, String value, int maxAge) {
        response.addHeader("Set-Cookie", COOKIE + "=" + value + "; Path=/; Max-Age=" + maxAge + "; Secure; HttpOnly; SameSite=Lax");
    }
}
