package com.ruoyi.auction.live;

import java.util.*;
import com.alibaba.fastjson2.JSON;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Public expert introduction, kept separate from private appraisal materials. */
@Service
public class LiveExpertProfile {
    @Autowired LiveStore db;
    @Autowired LiveService live;

    public Map<String,Object> read(long roomId,String token) {
        long uid=live.user(token);
        Map<String,Object> room=live.room(roomId,false);
        long expert=id(room.get("host_user_id"));
        require(uid==expert||Arrays.asList("preview","live","ended").contains(room.get("status")),"该直播间暂不可查看");
        return profile(expert,uid==expert,room);
    }

    private Map<String,Object> profile(long expert,boolean editable,Map<String,Object> room) {
        Map<String,Object> row=db.one("SELECT introduction,images,revision FROM live_expert_profile WHERE expert_user_id=?",expert);
        return map("editable",editable,"canSchedule",editable && "appraisal".equals(room.get("mode")) && !"cancelled".equals(room.get("status")),"introduction",row==null?"":row.get("introduction"),
            "images",row==null?Collections.emptyList():JSON.parseArray(String.valueOf(row.get("images")),String.class),
            "revision",row==null?0:row.get("revision"));
    }

    @Transactional
    public Map<String,Object> save(long roomId,String token,Map<String,Object> body) {
        long uid=live.user(token);
        Map<String,Object> room=live.room(roomId,true);
        live.host(room,uid,false);
        String introduction=text(body.get("introduction"),2000,false);
        int revision=integer(body.get("revision"),0,Integer.MAX_VALUE-1);
        require(body.get("images") instanceof List,"简介图片格式无效");
        List<?> raw=(List<?>)body.get("images");
        require(raw.size()<=4,"简介最多上传4张图片");
        List<String> images=new ArrayList<>();
        for(Object value:raw) {
            require(value instanceof String,"简介图片格式无效");
            String path=(String)value;
            // Only public raster uploads. Never expose private appraisal image endpoints or remote URLs.
            require(path.length()<=255&&path.matches("/profile/upload/[0-9]{4}/[0-9]{2}/[0-9]{2}/[A-Za-z0-9_-]+\\.(?i:jpg|jpeg|png|webp)"),"请通过图片上传添加简介图片");
            require(!images.contains(path),"请勿重复添加同一张图片");
            images.add(path);
        }
        db.update("INSERT IGNORE INTO live_expert_profile(expert_user_id,introduction,images,revision) VALUES(?,'','[]',0)",uid);
        require(db.update("UPDATE live_expert_profile SET introduction=?,images=?,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE expert_user_id=? AND revision=?",introduction,JSON.toJSONString(images),uid,revision)==1,"简介已在其他页面修改，请重新载入后再编辑");
        return profile(uid,true,room);
    }
}
