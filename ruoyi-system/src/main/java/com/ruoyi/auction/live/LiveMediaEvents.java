package com.ruoyi.auction.live;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import com.alibaba.fastjson2.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** TRTC room/media webhook: authenticate original bytes, deduplicate, order by event time. */
@Service
public class LiveMediaEvents {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired LiveMediaConfiguration config;
    @Autowired LiveCallClock calls;
    public boolean configured(){return config.appId>0&&config.callbackSecret!=null&&config.callbackSecret.matches("[A-Za-z0-9]{16,32}");}
    public boolean authentic(byte[] body,String appId,String signature){
        if(!configured()||!String.valueOf(config.appId).equals(appId)||body.length>16384||signature==null)return false;
        try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(config.callbackSecret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));return MessageDigest.isEqual(mac.doFinal(body),Base64.getDecoder().decode(signature));}
        catch(Exception invalid){return false;}
    }
    static String hash(String data){try{byte[] digest=MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8));StringBuilder s=new StringBuilder();for(byte b:digest)s.append(String.format("%02x",b));return s.toString();}catch(Exception e){throw new IllegalStateException(e);}}
    @Transactional(rollbackFor=Exception.class)
    public void receive(byte[] body,String appId,String signature){
        require(authentic(body,appId,signature),"音视频回调签名无效");
        JSONObject envelope=JSON.parseObject(body);require(envelope!=null,"音视频回调格式无效");
        long now=db.now(),sent=envelope.getLongValue("CallbackTs");require(sent>now-300000&&sent<=now+10000,"音视频回调已过期");
        int group=envelope.getIntValue("EventGroupId"),type=envelope.getIntValue("EventType");
        if(!((group==1&&(type==103||type==104||type==102))||(group==2&&(type==201||type==202))))return;
        JSONObject info=envelope.getJSONObject("EventInfo");require(info!=null,"音视频事件缺少详情");
        long rid=id(info.get("RoomId")),at=info.containsKey("EventMsTs")?info.getLongValue("EventMsTs"):info.getLongValue("EventTs")*1000;
        require(at>0&&at<=sent+10000,"音视频事件时间无效");String user=type==102?"":info.getString("UserId");
        if(user==null||(!user.matches("host_[0-9]+|guest_[0-9]+")&&type!=102))return;
        Map<String,Object> r=db.one("SELECT * FROM live_room WHERE id=? FOR UPDATE",rid);if(r==null)return;
        String key=hash(config.appId+":"+rid+":"+user+":"+type+":"+at);
        if(db.count("SELECT COUNT(*) FROM live_media_event WHERE event_key=?",key)>0)return;
        boolean changed=false;
        if(type==102){
            changed=db.update("UPDATE live_media_peer SET present=0,video_active=0,room_event_ms=? WHERE room_id=? AND issued_ms<=? AND room_event_ms<=?",at,rid,at,at)>0;
        }else{
            Map<String,Object> peer=db.one("SELECT * FROM live_media_peer WHERE room_id=? AND rtc_user_id=?",rid,user);
            if(peer!=null&&at>=((Number)peer.get("issued_ms")).longValue()){
                long last=((Number)peer.get(group==1?"room_event_ms":"video_event_ms")).longValue();
                // Stop/exit wins ties. Late starts cannot revive a newer stopped session.
                boolean start=type==103||type==201;
                if(at>last||(!start&&at==last)){
                    if(group==1)changed=db.update("UPDATE live_media_peer SET present=?,room_event_ms=? WHERE room_id=? AND rtc_user_id=?",start,at,rid,user)>0;
                    else if(at>=((Number)peer.get("room_event_ms")).longValue())changed=db.update("UPDATE live_media_peer SET video_active=?,video_event_ms=? WHERE room_id=? AND rtc_user_id=?",start,at,rid,user)>0;
                }
            }
        }
        db.update("INSERT INTO live_media_event(event_key,room_id,rtc_user_id,event_type,event_ms,accepted) VALUES(?,?,?,?,?,?)",key,rid,user,type,at,changed);
        if(changed&&r.get("active_entry_id")!=null&&(type==102||user.equals("host_"+rid)||user.equals("guest_"+r.get("active_entry_id")))){
            long eid=id(r.get("active_entry_id"));
            if(type==102||type==104||type==202)calls.pause(eid,Math.min(now,at));
            Map<String,Object> e=db.one("SELECT * FROM live_entry WHERE id=? FOR UPDATE",eid);
            if(e!=null&&Arrays.asList("invited","connected").contains(e.get("status")))live.reconcileCall(r,e,now);
            live.event(rid,"media",map("changed",true),null);
        }
    }
}
