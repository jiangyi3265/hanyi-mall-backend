package com.ruoyi.web.controller.auction;

import java.util.Map;
import com.ruoyi.common.annotation.Anonymous;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.auction.service.SupportAiService;
import com.ruoyi.auction.service.SupportService;
import com.ruoyi.common.core.domain.AjaxResult;

@Anonymous
@RestController
@RequestMapping("/app/support")
public class AuctionSupportController {
    @Autowired private AuctionAppService app;
    @Autowired private SupportService service;
    @Autowired private SupportAiService ai;
    /** Chat window bootstrap: whether to show the AI layout, plus the welcome line and service hours. Login required like the rest of the chat. */
    @GetMapping("/config")
    public AjaxResult config(@RequestHeader("X-App-Token") String token) {app.userId(token);return AjaxResult.success(ai.publicConfig());}
    @GetMapping("/messages")
    public AjaxResult messages(@RequestHeader("X-App-Token") String token,@RequestParam(required=false) Long afterId,@RequestParam(required=false) Long beforeId) {return AjaxResult.success(service.messages(app.userId(token),afterId,beforeId));}
    @PostMapping("/messages")
    public AjaxResult send(@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> body) {return AjaxResult.success(service.send(app.userId(token),"user",null,body));}
    @PostMapping("/read/{messageId}")
    public AjaxResult read(@RequestHeader("X-App-Token") String token,@PathVariable Long messageId) {service.read(app.userId(token),"user",messageId);return AjaxResult.success();}
    /** Body may carry reason; returns the state so the client switches its banner without waiting for the next poll. */
    @PostMapping("/handoff")
    public AjaxResult handoff(@RequestHeader("X-App-Token") String token,@RequestBody(required=false) Map<String,Object> body) {return AjaxResult.success(service.handoff(app.userId(token),body));}
    /** Body: messageId + value (solved/unsolved) on an AI reply of this customer's own thread. */
    @PostMapping("/feedback")
    public AjaxResult feedback(@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> body) {service.feedback(app.userId(token),body);return AjaxResult.success();}
}
