package com.ruoyi.web.controller.auction;

import java.util.Collections;
import javax.servlet.http.HttpServletRequest;
import com.ruoyi.auction.live.LiveMediaEvents;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Anonymous
@RestController
public class LiveMediaCallbackController {
    @Autowired LiveMediaEvents events;
    @PostMapping("/app/live/media/events")
    public ResponseEntity<?> receive(HttpServletRequest request)throws java.io.IOException {
        if(!events.configured())return ResponseEntity.status(503).build();
        byte[] body=request.getInputStream().readNBytes(16385);
        if(body.length>16384)return ResponseEntity.status(413).build();
        String app=request.getHeader("SdkAppId"),sign=request.getHeader("Sign");
        if(!events.authentic(body,app,sign))return ResponseEntity.status(401).build();
        try{events.receive(body,app,sign);return ResponseEntity.ok(Collections.singletonMap("code",0));}
        catch(ServiceException|com.alibaba.fastjson2.JSONException invalid){return ResponseEntity.badRequest().build();}
    }
}
