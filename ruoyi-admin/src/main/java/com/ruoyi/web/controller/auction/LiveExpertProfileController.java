package com.ruoyi.web.controller.auction;

import java.util.Map;
import com.ruoyi.auction.live.LiveExpertProfile;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Anonymous
@RestController
@RequestMapping("/app/live/rooms/{roomId}/expert-profile")
public class LiveExpertProfileController {
    @Autowired LiveExpertProfile profiles;
    @Autowired com.ruoyi.auction.live.LiveExpertBookings bookings;

    @GetMapping("/schedule")
    public ResponseEntity<AjaxResult> schedule(@PathVariable long roomId,@RequestHeader(value="X-App-Token",required=false) String token) {
        return ResponseEntity.ok().header("Cache-Control","no-store, private").body(AjaxResult.success(bookings.schedule(roomId,token)));
    }
    @PostMapping("/schedule")
    public AjaxResult configure(@PathVariable long roomId,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> body) {
        bookings.configure(roomId,token,body);
        return AjaxResult.success();
    }
    @PostMapping("/schedule/{slot}/book")
    public AjaxResult book(@PathVariable long roomId,@PathVariable long slot,@RequestHeader("X-App-Token") String token) {
        bookings.book(roomId,slot,token);
        return AjaxResult.success();
    }
    @GetMapping public ResponseEntity<AjaxResult> read(@PathVariable long roomId,@RequestHeader("X-App-Token") String token) {
        return ResponseEntity.ok().header("Cache-Control","no-store, private").body(AjaxResult.success(profiles.read(roomId,token)));
    }
    @PostMapping public ResponseEntity<AjaxResult> save(@PathVariable long roomId,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> body) {
        return ResponseEntity.ok().header("Cache-Control","no-store, private").body(AjaxResult.success(profiles.save(roomId,token,body)));
    }
}
