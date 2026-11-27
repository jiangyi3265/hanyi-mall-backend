package com.ruoyi.web.controller.auction;

import com.ruoyi.auction.live.LiveImageAppraisalAdmin;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/auction/admin/live/image-appraisals")
@PreAuthorize("@ss.hasPermi('auction:live:manage')")
public class LiveImageAppraisalAdminController extends BaseController {
    @Autowired LiveImageAppraisalAdmin service;
    @GetMapping public ResponseEntity<AjaxResult> list(@RequestParam(defaultValue="pending") String status,@RequestParam(defaultValue="1") int pageNum){return result(service.list(status,pageNum));}
    @GetMapping("/{eid}") public ResponseEntity<AjaxResult> read(@PathVariable long eid){return result(service.read(eid));}
    @PostMapping("/{eid}/claim") public ResponseEntity<AjaxResult> claim(@PathVariable long eid){return result(service.claim(eid,getUsername()));}
    @GetMapping("/{eid}/video") public ResponseEntity<byte[]> video(@PathVariable long eid){return media(service.video(eid),"video/mp4");}
    @GetMapping("/{eid}/voice") public ResponseEntity<byte[]> voice(@PathVariable long eid){return media(service.voice(eid),"audio/wav");}
    private ResponseEntity<AjaxResult> result(Object data){return ResponseEntity.ok().header("Cache-Control","no-store").body(success(data));}
    private ResponseEntity<byte[]> media(byte[] bytes,String type){return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type",type).body(bytes);}
}
