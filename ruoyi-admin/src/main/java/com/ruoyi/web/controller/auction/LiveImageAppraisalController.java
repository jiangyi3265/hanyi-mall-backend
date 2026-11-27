package com.ruoyi.web.controller.auction;

import java.util.Map;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.auction.live.LiveImageAppraisals;
import com.ruoyi.auction.live.LiveAppraisalVoice;
import org.springframework.web.multipart.MultipartFile;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
// Storefront sessions use X-App-Token; each private operation validates it in the service.
@Anonymous
@RequestMapping("/app/live/image-appraisals")
public class LiveImageAppraisalController {
    @Autowired LiveImageAppraisals service;
    @Autowired com.ruoyi.auction.live.LiveImageAppraisalSettings settings;
    @Autowired LiveAppraisalVoice voice;
    @Autowired com.ruoyi.auction.live.LiveAppraisalVideo video;
    private ResponseEntity<AjaxResult> result(Object data){return ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(data));}
    @GetMapping("/options") public ResponseEntity<AjaxResult> options(@RequestParam long roomId){return result(service.options(roomId));}
    @GetMapping("/settings") public ResponseEntity<AjaxResult> settings(@RequestHeader("X-App-Token")String token,@RequestParam long roomId){return result(settings.read(roomId,token,false));}
    @PutMapping("/settings") public ResponseEntity<AjaxResult> settings(@RequestHeader("X-App-Token")String token,@RequestParam long roomId,@RequestBody Map<String,Object>b){return result(settings.save(roomId,token,false,"",b));}
    @GetMapping public ResponseEntity<AjaxResult> list(@RequestHeader("X-App-Token")String token,@RequestParam(defaultValue="client")String role,@RequestParam(defaultValue="1")int page){return result(service.list(token,role,page));}
    @PostMapping public ResponseEntity<AjaxResult> create(@RequestHeader("X-App-Token")String token,@RequestParam long roomId,@RequestBody Map<String,Object>b){return result(service.create(roomId,token,b));}
    @GetMapping("/{eid}") public ResponseEntity<AjaxResult> read(@PathVariable long eid,@RequestHeader("X-App-Token")String token){return result(service.read(eid,token));}
    @PostMapping("/{eid}/checkout") public ResponseEntity<AjaxResult> checkout(@PathVariable long eid,@RequestHeader("X-App-Token")String token,@RequestBody Map<String,Object>b){return result(service.checkout(eid,token,b));}
    @PostMapping("/{eid}/claim") public ResponseEntity<AjaxResult> claim(@PathVariable long eid,@RequestHeader("X-App-Token")String token){return result(service.claim(eid,token));}
    @PostMapping("/{eid}/cancel") public ResponseEntity<AjaxResult> cancel(@PathVariable long eid,@RequestHeader("X-App-Token")String token){return result(service.cancel(eid,token));}
    @PostMapping("/{eid}/voice") public ResponseEntity<AjaxResult> uploadVoice(@PathVariable long eid,@RequestHeader("X-App-Token")String token,@RequestParam MultipartFile file)throws java.io.IOException{voice.checkUpload(eid,token);return result(voice.save(eid,token,voice.decode(file)));}
    @DeleteMapping("/{eid}/voice") public ResponseEntity<AjaxResult> removeVoice(@PathVariable long eid,@RequestHeader("X-App-Token")String token){return result(voice.remove(eid,token));}
    @GetMapping("/{eid}/voice") public ResponseEntity<byte[]> readVoice(@PathVariable long eid,@RequestHeader("X-App-Token")String token){return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type","audio/wav").body(voice.read(eid,token));}
    @PostMapping("/{eid}/video") public ResponseEntity<AjaxResult> uploadVideo(@PathVariable long eid,@RequestHeader("X-App-Token")String token,@RequestParam MultipartFile file)throws java.io.IOException{video.checkUpload(eid,token);return result(video.save(eid,token,video.decode(file)));}
    @DeleteMapping("/{eid}/video") public ResponseEntity<AjaxResult> removeVideo(@PathVariable long eid,@RequestHeader("X-App-Token")String token){return result(video.remove(eid,token));}
    @GetMapping("/{eid}/video") public ResponseEntity<byte[]> readVideo(@PathVariable long eid,@RequestHeader("X-App-Token")String token){return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type","video/mp4").body(video.read(eid,token));}
}

