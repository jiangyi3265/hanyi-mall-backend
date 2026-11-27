package com.ruoyi.auction.live;

import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import static com.ruoyi.auction.live.LiveRules.*;

/** Room lock must be held for writes. Cloud proof AND fresh bilateral media heartbeats are required. */
@Service
public class LiveCallClock {
    static final long HEARTBEAT_GRACE_MS=12000;
    @Autowired LiveStore db;
    void ensure(long eid){db.update("INSERT IGNORE INTO live_call_clock(entry_id) VALUES(?)",eid);}
    Map<String,Object> clock(long eid){return db.one("SELECT c.*,a.limit_ms,COALESCE(a.revision,0) timing_revision FROM live_call_clock c LEFT JOIN live_call_time_adjustment a ON a.entry_id=c.entry_id WHERE c.entry_id=?",eid);}
    long limit(Map<String,Object> e,Map<String,Object> c){return c.get("limit_ms")==null?((Number)e.get("duration_seconds")).longValue()*1000:n(c,"limit_ms");}
    long n(Map<String,Object> r,String key){Object v=r.get(key);return v==null?0:((Number)v).longValue();}
    void issue(long rid,String rtcUser,long now){
        db.update("INSERT INTO live_media_peer(room_id,rtc_user_id,issued_ms) VALUES(?,?,?) ON DUPLICATE KEY UPDATE issued_ms=VALUES(issued_ms),present=0,video_active=0,room_event_ms=0,video_event_ms=0",rid,rtcUser,now);
    }
    void heartbeat(long eid,boolean host,boolean ready,long now){
        ensure(eid);
        Map<String,Object> c=clock(eid);
        if(!ready||deadline(c)<=now)pause(eid,now);
        db.update(host?"UPDATE live_call_clock SET host_seen_ms=? WHERE entry_id=?":"UPDATE live_call_clock SET guest_seen_ms=? WHERE entry_id=?",ready?now:0,eid);
    }
    long deadline(Map<String,Object> c){return Math.min(n(c,"host_seen_ms"),n(c,"guest_seen_ms"))+HEARTBEAT_GRACE_MS;}
    boolean ready(long rid,long eid,long now){
        Map<String,Object> c=clock(eid);
        if(c==null||n(c,"host_seen_ms")==0||n(c,"guest_seen_ms")==0||deadline(c)<=now)return false;
        return db.count("SELECT COUNT(*) FROM live_media_peer WHERE room_id=? AND ((rtc_user_id=? AND issued_ms<=?) OR (rtc_user_id=? AND issued_ms<=?)) AND present=1 AND video_active=1 AND room_event_ms>=issued_ms AND video_event_ms>=room_event_ms",rid,"host_"+rid,n(c,"host_seen_ms"),"guest_"+eid,n(c,"guest_seen_ms"))==2;
    }
    void start(long eid,long now){ensure(eid);db.update("UPDATE live_call_clock SET running_since_ms=?,paused_at_ms=NULL WHERE entry_id=? AND running_since_ms IS NULL",now,eid);}
    void pause(long eid,long at){
        Map<String,Object> c=clock(eid);if(c==null||c.get("running_since_ms")==null)return;
        long elapsed=Math.max(0,Math.min(at,deadline(c))-n(c,"running_since_ms"));
        db.update("UPDATE live_call_clock c JOIN live_entry e ON e.id=c.entry_id LEFT JOIN live_call_time_adjustment a ON a.entry_id=c.entry_id SET c.served_ms=LEAST(c.served_ms+?,COALESCE(a.limit_ms,e.duration_seconds*1000)),c.running_since_ms=NULL,c.paused_at_ms=? WHERE c.entry_id=?",elapsed,Math.min(at,deadline(c)),eid);
    }
    long elapsed(Map<String,Object> c,long now){return n(c,"served_ms")+(c.get("running_since_ms")==null?0:Math.max(0,Math.min(now,deadline(c))-n(c,"running_since_ms")));}
    long refresh(long rid,Map<String,Object> e,long now){
        long eid=id(e.get("id"));ensure(eid);Map<String,Object> c=clock(eid);
        // Expired lease is paused before renewing; network gaps are never counted on resume.
        if(c.get("running_since_ms")!=null&&deadline(c)<=now)pause(eid,deadline(c));
        if(!ready(rid,eid,now))pause(eid,now);
        else if("connected".equals(e.get("status")))start(eid,now);
        c=clock(eid);return Math.max(0,limit(e,c)-elapsed(c,now));
    }
    /** Caller holds the room and entry locks, and has verified the active host/call. */
    Map<String,Object> adjustRemaining(long rid,Map<String,Object> e,Map<String,Object> body,long now){
        int seconds=integer(body.get("remaining_seconds"),1,999999);
        long eid=id(e.get("id"));ensure(eid);Map<String,Object> c=clock(eid);
        require(String.valueOf(n(c,"timing_revision")).equals(String.valueOf(body.get("revision"))),"连麦时长已更新，请重新读取后调整");
        long before=refresh(rid,e,now);require(before>0,"本次连麦时间已用完，请等待结束后重新申请");
        // Settle only verified service time. A disconnected gap must not count,
        // and an edit must never manufacture fresh media proof or heartbeats.
        pause(eid,now);c=clock(eid);long budget=Math.addExact(n(c,"served_ms"),seconds*1000L),revision=n(c,"timing_revision")+1;
        db.update("INSERT INTO live_call_time_adjustment(entry_id,limit_ms,revision) VALUES(?,?,?) ON DUPLICATE KEY UPDATE limit_ms=VALUES(limit_ms),revision=VALUES(revision),updated_at=CURRENT_TIMESTAMP(3)",eid,budget,revision);
        refresh(rid,e,now);
        return map("remaining_seconds",seconds,"previous_remaining_ms",before,"limit_ms",budget,"revision",revision);
    }
    void decorate(Map<String,Object> e,long now){
        if(e==null)return;Map<String,Object> c=clock(id(e.get("id")));if(c==null)return;
        long consumed=elapsed(c,now),limit=limit(e,c);
        e.put("served_ms",Math.min(limit,consumed));e.put("call_remaining_ms",Math.max(0,limit-consumed));
        e.put("call_duration_ms",limit);e.put("timing_revision",n(c,"timing_revision"));
        boolean paused=c.get("running_since_ms")==null||deadline(c)<=now;
        e.put("call_paused",paused);e.put("call_clock_ms",now);e.put("call_lease_until_ms",paused?now:deadline(c));
    }
}
