package com.ruoyi.auction.live;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Pausing new urgent submissions never cancels an accepted payment order. */
@Service
public class LiveImageAppraisalSettings {
    @Autowired LiveStore db;
    @Autowired LiveService live;

    public boolean urgentAccepting(long roomId,boolean lock) {
        Map<String,Object> row=db.one("SELECT urgent_accepting FROM live_image_appraisal_settings WHERE room_id=?"+(lock?" FOR UPDATE":""),roomId);
        return row==null||yes(row.get("urgent_accepting"));
    }
    // Call only while the room is locked, matching the settings writer's lock order.
    public void requireUrgentAllowed(long roomId,String urgency) {
        require(!"urgent".equals(urgency)||urgentAccepting(roomId,true),"专家已暂停加急接单，请选择普通鉴宝或稍后再试");
    }
    public Map<String,Object> read(long roomId,String token,boolean admin) {
        long uid=admin?0:live.user(token);Map<String,Object> room=live.room(roomId,false);
        return snapshot(roomId,admin||id(room.get("host_user_id"))==uid);
    }
    private Map<String,Object> snapshot(long roomId,boolean editable) {
        Map<String,Object> row=db.one("SELECT urgent_accepting,revision FROM live_image_appraisal_settings WHERE room_id=?",roomId);
        return map("roomId",roomId,"editable",editable,"urgentAccepting",row==null||yes(row.get("urgent_accepting")),"revision",row==null?0:row.get("revision"));
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(long roomId,String token,boolean admin,String actor,Map<String,Object> body) {
        long uid=admin?0:live.user(token);Map<String,Object> room=live.room(roomId,true);live.host(room,uid,admin);
        require(body.get("urgentAccepting") instanceof Boolean,"请选择是否接受加急鉴宝");
        int revision=integer(body.get("revision"),0,Integer.MAX_VALUE-1);boolean accepting=(Boolean)body.get("urgentAccepting");
        db.update("INSERT IGNORE INTO live_image_appraisal_settings(room_id) VALUES(?)",roomId);
        require(db.update("UPDATE live_image_appraisal_settings SET urgent_accepting=?,revision=revision+1,updated_by=?,updated_at=CURRENT_TIMESTAMP(3) WHERE room_id=? AND revision=?",accepting?1:0,admin?text(actor,100,true):"user:"+uid,roomId,revision)==1,"接单设置已在其他页面修改，请重新载入后操作");
        live.audit(roomId,admin?actor:"user:"+uid,"image_appraisal_urgent_setting",null,map("urgentAccepting",accepting),"");
        return snapshot(roomId,true);
    }
}
