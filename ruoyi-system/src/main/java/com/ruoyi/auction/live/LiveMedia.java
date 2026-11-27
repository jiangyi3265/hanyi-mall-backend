package com.ruoyi.auction.live;

import java.util.*;
import com.tencentcloud.TLSSigAPIv2;
import com.tencentcloudapi.common.Credential;
import com.tencentcloudapi.common.profile.*;
import com.tencentcloudapi.trtc.v20190722.TrtcClient;
import com.tencentcloudapi.trtc.v20190722.models.RemoveUserRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Secrets never leave the server. Audience has receive-only cloud-enforced privileges. */
@Service
public class LiveMedia {
    @Autowired LiveMediaConfiguration config;
    @Autowired LiveService live;
    @Autowired LivePresentation presentations;
    @Autowired com.ruoyi.auction.service.AuctionAppService app;
    @Autowired LiveStore db;
    @Autowired LiveCallClock calls;
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> credentials(long rid,String token) {return credentials(rid,token,false);}
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> preview(long rid,String token) {return credentials(rid,token,true);}
    private Map<String,Object> roomForPreview(long rid) {
        live.available();
        // Concurrent previews only read. Keep the room active until the audience credentials have been issued.
        Map<String,Object> room=db.one("SELECT status FROM live_room WHERE id=? LOCK IN SHARE MODE",rid);
        require(room!=null,"直播间不存在");
        return room;
    }
    private Map<String,Object> credentials(long rid,String token,boolean preview) {
        Map<String,Object> r=preview?roomForPreview(rid):live.room(rid,true);live.active(r,null);require(rid<=4294967294L,"直播房间编号超出媒体服务范围");
        Map<String,Object> u=app.optionalUser(token);Long uid=u==null?null:id(u.get("userId"));
        if(uid!=null)live.allowed(rid,uid,"view");
        Map<String,Object> display=null;
        if(preview){
            display=map("presentation",presentations.read(rid),"serverNow",db.now());
            if(!config.ready())return display;
        }
        require(config.ready(),"音视频服务暂未就绪");
        boolean host=!preview&&uid!=null&&uid==id(r.get("host_user_id"));boolean publisher=host;
        String rtcUser=host?"host_"+rid:"viewer_"+UUID.randomUUID().toString().replace("-","").substring(0,24);
        Long eid=null;
        if(!preview&&uid!=null&&!host&&r.get("active_entry_id")!=null) {
            Map<String,Object> e=db.one("SELECT * FROM live_entry WHERE id=? AND user_id=? AND status IN ('invited','connected')",r.get("active_entry_id"),uid);
            if(e!=null) {
                live.allowed(rid,uid,"cohost");long now=db.now();
                require("connected".equals(e.get("status"))||(epoch(e.get("invited_at"))+30000>now&&(e.get("refund_due")==null||epoch(e.get("refund_due"))>now)),"邀请已失效");
                publisher=true;eid=id(e.get("id"));rtcUser="guest_"+eid;
            }
        }
        TLSSigAPIv2 signer=new TLSSigAPIv2(config.appId,config.sdkSecret);
        long ttl=publisher&&!host?30:3600,privilege=publisher?63:42;
        if(publisher){if(r.get("active_entry_id")!=null)calls.pause(id(r.get("active_entry_id")),db.now());calls.issue(rid,rtcUser,db.now());}
        Map<String,Object> access=map("sdkAppId",config.appId,"roomId",rid,"userId",rtcUser,"userSig",signer.genUserSig(rtcUser,ttl),"privateMapKey",signer.genPrivateMapKey(rtcUser,ttl,rid,privilege),"role",publisher?"anchor":"audience","hostUserId","host_"+rid,"entryId",eid,"expiresIn",ttl);
        if(preview){display.put("media",access);return display;}
        return access;
    }
    @Scheduled(fixedDelay=2000,initialDelay=15000)
    public void revokeExpiredPublishers() {
        if(!live.enabled()||!config.ready())return;
        for(Map<String,Object> r:db.list("SELECT * FROM live_media_revoke WHERE until_at>NOW() AND (next_attempt IS NULL OR next_attempt<NOW()) ORDER BY next_attempt,until_at LIMIT 10")) {
            try {
                HttpProfile http=new HttpProfile();http.setConnTimeout(3);http.setReadTimeout(5);ClientProfile profile=new ClientProfile();profile.setHttpProfile(http);
                TrtcClient client=new TrtcClient(new Credential(config.secretId,config.secretKey),config.region,profile);
                RemoveUserRequest request=new RemoveUserRequest();request.setSdkAppId(config.appId);request.setRoomId(id(r.get("room_id")));request.setUserIds(new String[]{r.get("rtc_user_id").toString()});client.RemoveUser(request);
                db.update("UPDATE live_media_revoke SET next_attempt=DATE_ADD(NOW(),INTERVAL 5 SECOND) WHERE room_id=? AND rtc_user_id=?",r.get("room_id"),r.get("rtc_user_id"));
            }catch(Exception failure){db.update("UPDATE live_media_revoke SET next_attempt=DATE_ADD(NOW(),INTERVAL 5 SECOND) WHERE room_id=? AND rtc_user_id=?",r.get("room_id"),r.get("rtc_user_id"));}
        }
        db.update("DELETE FROM live_media_revoke WHERE until_at<DATE_SUB(NOW(),INTERVAL 1 DAY)");
    }
}
