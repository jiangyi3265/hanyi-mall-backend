package com.ruoyi.web.controller.auction;

import java.util.Map;
import com.ruoyi.auction.live.LiveImageAppraisalSettings;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/auction/admin/live/rooms/{roomId}/image-appraisal-settings")
@PreAuthorize("@ss.hasPermi('auction:live:manage')")
public class LiveImageAppraisalSettingsAdminController extends BaseController {
    @Autowired LiveImageAppraisalSettings settings;
    private ResponseEntity<AjaxResult> result(Object data){return ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(data));}
    @GetMapping public ResponseEntity<AjaxResult> read(@PathVariable long roomId){return result(settings.read(roomId,null,true));}
    @PutMapping public ResponseEntity<AjaxResult> save(@PathVariable long roomId,@RequestBody Map<String,Object> body){return result(settings.save(roomId,null,true,getUsername(),body));}
}
