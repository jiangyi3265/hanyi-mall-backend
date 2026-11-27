package com.ruoyi.auction.live;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.HashMap;
import com.ruoyi.auction.service.AuctionAppService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import static com.ruoyi.auction.live.LiveRules.*;

@Service
public class LiveExpertBookings {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired AuctionAppService app;

    private long expert(long room, boolean lock) {
        Map<String,Object> r=live.room(room,lock);
        require("appraisal".equals(r.get("mode")) && !"cancelled".equals(r.get("status")), "此房间不接受鉴宝预约");
        return id(r.get("host_user_id"));
    }

    private void lockSchedule(long expert) {
        db.update("INSERT IGNORE INTO live_expert_booking_settings(expert_id) VALUES(?)",expert);
        db.one("SELECT expert_id FROM live_expert_booking_settings WHERE expert_id=? FOR UPDATE",expert);
    }

    private boolean paused(long expert) {
        return db.count("SELECT COUNT(*) FROM live_expert_booking_settings WHERE expert_id=? AND paused=1",expert)>0;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> schedule(long room,String token) {
        Map<String,Object> r=live.room(room,false),user=app.optionalUser(token);
        long expert=id(r.get("host_user_id")),viewer=user==null?0:id(user.get("userId"));
        require("appraisal".equals(r.get("mode")) && !"cancelled".equals(r.get("status")) &&
                (viewer==expert || !"draft".equals(r.get("status"))),"该预约暂未开放");
        if(viewer!=0)live.allowed(room,viewer,"view");
        long now=db.now();
        List<Map<String,Object>> slots=db.list("SELECT s.id,s.start_ms,s.end_ms,s.capacity,COUNT(b.viewer_id) booked,"+
                " COUNT(CASE WHEN b.viewer_id=? THEN 1 END) mine FROM live_expert_slot s LEFT JOIN live_expert_booking b ON b.slot_id=s.id"+
                " WHERE s.room_id=? AND s.expert_id=? AND s.end_ms>? GROUP BY s.id ORDER BY s.start_ms",viewer,room,expert,now);
        if(viewer!=0 && viewer==expert && !slots.isEmpty()){
            Map<Long,List<Map<String,Object>>> rosters=new HashMap<>();
            for(Map<String,Object> slot:slots){
                List<Map<String,Object>> attendees=new ArrayList<>();
                slot.put("attendees",attendees);
                rosters.put(id(slot.get("id")),attendees);
            }
            for(Map<String,Object> attendee:db.list("SELECT s.id slotId,b.viewer_id userId,"+
                    "COALESCE(NULLIF(TRIM(u.real_name),''),u.nickname) displayName,u.profile_intro profileIntro"+
                    " FROM live_expert_slot s JOIN live_expert_booking b ON b.slot_id=s.id"+
                    " JOIN auc_user u ON u.user_id=b.viewer_id JOIN live_room r ON r.id=s.room_id AND r.host_user_id=s.expert_id"+
                    " WHERE s.room_id=? AND s.expert_id=? AND s.end_ms>? ORDER BY s.id,b.viewer_id",room,expert,now)){
                List<Map<String,Object>> roster=rosters.get(id(attendee.remove("slotId")));
                if(roster!=null)roster.add(attendee);
            }
        }
        return map("paused",paused(expert),"slots",slots,"now",now);
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public void configure(long room,String token,Map<String,Object> body) {
        long uid=live.user(token),expert=expert(room,true);
        require(uid==expert,"仅本场专家可设置排班");
        lockSchedule(expert);
        if(body.containsKey("paused")){
            require(body.get("paused") instanceof Boolean,"请选择预约状态");
            db.update("UPDATE live_expert_booking_settings SET paused=? WHERE expert_id=?",body.get("paused"),expert);
            return;
        }
        long start=id(body.get("start")),end=id(body.get("end"));
        int capacity=integer(body.get("capacity"),1,9999);
        require(start>db.now() && end>start,"请选择将来的有效时段");
        if(db.count("SELECT COUNT(*) FROM live_expert_slot WHERE expert_id=? AND room_id=? AND start_ms=? AND end_ms=? AND capacity=?",expert,room,start,end,capacity)>0)return;
        require(db.count("SELECT COUNT(*) FROM live_expert_slot WHERE expert_id=? AND start_ms<? AND end_ms>?",expert,end,start)==0,"与已发布的排班重叠");
        db.update("INSERT INTO live_expert_slot(expert_id,room_id,start_ms,end_ms,capacity) VALUES(?,?,?,?,?)",expert,room,start,end,capacity);
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public void book(long room,long slot,String token) {
        long uid=live.user(token);
        Map<String,Object> r=live.room(room,true);
        long expert=id(r.get("host_user_id"));
        require(uid!=expert && "appraisal".equals(r.get("mode")) && List.of("preview","live","ended").contains(r.get("status")),"此房间暂不可预约");
        live.allowed(room,uid,"view");
        lockSchedule(expert);
        Map<String,Object> s=db.one("SELECT start_ms,capacity FROM live_expert_slot WHERE id=? AND room_id=? AND expert_id=? FOR UPDATE",slot,room,expert);
        require(s!=null,"预约时段不存在");
        if(db.count("SELECT COUNT(*) FROM live_expert_booking WHERE slot_id=? AND viewer_id=?",slot,uid)>0)return;
        require(!paused(expert) && id(s.get("start_ms"))>db.now(),"预约已暂停或时段已开始");
        require(db.count("SELECT COUNT(*) FROM live_expert_booking WHERE slot_id=?",slot)<id(s.get("capacity")),"此时段预约已满");
        db.update("INSERT INTO live_expert_booking(slot_id,viewer_id) VALUES(?,?)",slot,uid);
    }
}
