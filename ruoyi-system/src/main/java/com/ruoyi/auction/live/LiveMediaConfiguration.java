package com.ruoyi.auction.live;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LiveMediaConfiguration {
    @Value("${live.media.ready:false}") boolean reviewed;
    @Value("${live.trtc.app-id:0}") long appId;
    @Value("${live.trtc.sdk-secret:}") String sdkSecret;
    @Value("${live.trtc.secret-id:}") String secretId;
    @Value("${live.trtc.secret-key:}") String secretKey;
    @Value("${live.trtc.region:ap-guangzhou}") String region;
    @Value("${live.trtc.callback-secret:}") String callbackSecret="";
    public boolean ready() {return reviewed&&appId>0&&!sdkSecret.isEmpty()&&!secretId.isEmpty()&&!secretKey.isEmpty()&&callbackSecret.matches("[A-Za-z0-9]{16,32}");}
}
