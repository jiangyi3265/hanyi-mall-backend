package com.ruoyi.auction.live;

import java.io.IOException;
import java.util.Map;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.utils.file.FileUploadUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import static com.ruoyi.auction.live.LiveRules.*;

/** Host-managed public teaching media; never accepts a URL or a private appraisal file ID. */
@Service
public class LivePresentation {
    @Autowired LiveStore db;
    @Autowired AuctionAppService app;
    @Autowired LiveGiftMediaUpload media;
    @Value("${live.enabled:false}") boolean enabled;
    private static final String SELECT="SELECT p.*,a.media_url,a.media_type FROM live_room_presentation p LEFT JOIN live_presentation_asset a ON a.id=p.asset_id AND a.room_id=p.room_id WHERE p.room_id=?";

    public static Map<String,Object> defaults() {
        return map("layout",LivePresentationLayout.defaults(),"asset_id",null,"enabled",false,"placement","top","media_percent",50,"playing",false,
                "loop_playback",false,"duration_ms",0L,"position_ms",0L,"playback_at_ms",0L,"revision",0L,"media_url","","media_type","");
    }
    public Map<String,Object> read(long rid) {
        Map<String,Object> row=db.one(SELECT,rid);
        if(row==null)row=defaults();
        Map<String,Object> layout=db.one("SELECT layout_json FROM live_presentation_layout WHERE room_id=?",rid);
        row.put("layout",layout==null?LivePresentationLayout.defaults():LivePresentationLayout.normalize(JSON.parseObject(String.valueOf(layout.get("layout_json")))));
        row.remove("updated_by");row.remove("updated_at");row.remove("room_id");
        return row;
    }
    private long host(long rid,String token,boolean lock) {
        require(enabled,"直播功能尚未开放");
        Map<String,Object> user=app.requireUser(token);
        require("1".equals(String.valueOf(user.get("status"))),"账号已停用");
        Map<String,Object> room=db.one("SELECT host_user_id,status FROM live_room WHERE id=?"+(lock?" FOR UPDATE":""),rid);
        require(room!=null,"直播间不存在");
        long uid=id(user.get("userId"));
        require(uid==id(room.get("host_user_id")),"仅本场主播可设置讲解分屏");
        require(!"ended".equals(room.get("status"))&&!"cancelled".equals(room.get("status")),"已结束场次不可修改");
        return uid;
    }

    // Conversion runs without holding a room lock; authority is checked again when registering the asset.
    public Map<String,Object> upload(long rid,String token,MultipartFile file) throws IOException {
        long uid=host(rid,token,false);
        require(file!=null&&!file.isEmpty(),"请选择讲解图片或视频");
        String name=file.getOriginalFilename();
        require(name!=null&&name.matches("(?i).+\\.(jpg|jpeg|png|webp|mp4|webm)"),"请选择JPG、PNG、WebP、MP4或WebM文件");
        boolean video=name.matches("(?i).+\\.(mp4|webm)");
        require(file.getSize()<=(video?20:10)*1024L*1024L,"图片最大10MB，视频最大20MB");
        String url;
        try {url=video?media.uploadPresentation(file):FileUploadUtils.upload(RuoYiConfig.getUploadPath(),file,new String[]{"jpg","jpeg","png","webp"});}
        catch(com.ruoyi.common.exception.file.InvalidExtensionException ex){throw new com.ruoyi.common.exception.ServiceException("请选择JPG、PNG或WebP图片");}
        require(host(rid,token,false)==uid,"主播权限已变更，请重新进入直播间");
        long aid=db.insert("INSERT INTO live_presentation_asset(room_id,media_url,media_type,created_by) VALUES(?,?,?,?)",rid,url,video?"video":"image",uid);
        return map("id",aid,"media_url",url,"media_type",video?"video":"image");
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(long rid,String token,Map<String,Object> body) {
        long uid=host(rid,token,true),now=db.now();
        Map<String,Object> before=db.one("SELECT * FROM live_room_presentation WHERE room_id=? FOR UPDATE",rid);
        boolean exists=before!=null;if(before==null)before=defaults();
        long revision=number(body.get("revision"),0,Long.MAX_VALUE-1);
        require(revision==number(before.get("revision"),0,Long.MAX_VALUE-1),"讲解设置已更新，请刷新后重试");
        String action=text(body.get("action"),20,true);
        Map<String,Object> next=new java.util.HashMap<>(before);
        if("configure".equals(action)) {
            long aid=number(body.get("asset_id"),0,Long.MAX_VALUE-1);
            require(body.get("enabled") instanceof Boolean,"分屏开关无效");
            boolean active=Boolean.TRUE.equals(body.get("enabled"));
            require(!active||aid>0,"请先上传讲解素材");
            if(aid>0)require(db.one("SELECT id FROM live_presentation_asset WHERE id=? AND room_id=?",aid,rid)!=null,"讲解素材不属于本场直播");
            String placement=text(body.get("placement"),12,true);
            require("top".equals(placement)||"bottom".equals(placement),"分屏位置无效");
            int ratio=integer(body.get("media_percent"),30,70);
            if(aid!=(before.get("asset_id")==null?0:id(before.get("asset_id")))){next.put("loop_playback",false);next.put("duration_ms",0L);}
            if(aid!=(before.get("asset_id")==null?0:id(before.get("asset_id")))||!active) {next.put("playing",false);next.put("position_ms",0L);next.put("playback_at_ms",now);}
            next.put("asset_id",aid==0?null:aid);next.put("enabled",active);next.put("placement",placement);next.put("media_percent",ratio);
            if(body.containsKey("layout")) {
                String layout=JSON.toJSONString(LivePresentationLayout.normalize(body.get("layout")));
                db.update("INSERT INTO live_presentation_layout(room_id,layout_json) VALUES(?,?) ON DUPLICATE KEY UPDATE layout_json=VALUES(layout_json)",rid,layout);
            }
        } else {
            require(java.util.Arrays.asList("play","pause","seek","loop").contains(action),"讲解操作无效");
            require(yes(before.get("enabled")),"请先开启讲解分屏");
            Map<String,Object> asset=db.one("SELECT media_type FROM live_presentation_asset WHERE id=? AND room_id=?",before.get("asset_id"),rid);
            require(asset!=null&&"video".equals(asset.get("media_type")),"当前素材不是视频");
            long position=number(before.get("position_ms"),0,86400000);
            long duration=body.containsKey("duration_ms")?number(body.get("duration_ms"),1,86400000):number(before.get("duration_ms"),0,86400000);
            if(yes(before.get("playing")))position+=Math.max(0,now-number(before.get("playback_at_ms"),0,Long.MAX_VALUE));
            position=yes(before.get("loop_playback"))&&duration>0?position%duration:Math.min(duration>0?duration:86400000,position);
            if("seek".equals(action))position=number(body.get("position_ms"),0,86400000);
            if(duration>0)position=Math.min(position,duration);
            if("play".equals(action)&&duration>0&&position>=duration)position=0;
            if("loop".equals(action)){
                require(body.get("loop_playback") instanceof Boolean&&duration>0,"请等待视频加载后设置循环播放");
                next.put("loop_playback",body.get("loop_playback"));
            }
            next.put("duration_ms",duration);
            next.put("position_ms",position);next.put("playback_at_ms",now);
            if("play".equals(action)||"pause".equals(action))next.put("playing","play".equals(action));
        }
        Object[] values={next.get("asset_id"),yes(next.get("enabled")),next.get("placement"),next.get("media_percent"),yes(next.get("playing")),yes(next.get("loop_playback")),next.get("duration_ms"),next.get("position_ms"),next.get("playback_at_ms"),revision+1,uid,rid};
        if(exists)db.update("UPDATE live_room_presentation SET asset_id=?,enabled=?,placement=?,media_percent=?,playing=?,loop_playback=?,duration_ms=?,position_ms=?,playback_at_ms=?,revision=?,updated_by=?,updated_at=CURRENT_TIMESTAMP(3) WHERE room_id=?",values);
        else db.update("INSERT INTO live_room_presentation(asset_id,enabled,placement,media_percent,playing,loop_playback,duration_ms,position_ms,playback_at_ms,revision,updated_by,room_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",values);
        db.insert("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) VALUES(?,?,?,?,?,?)",rid,"user:"+uid,"room_presentation",rid,JSON.toJSONString(map("action",action,"revision",revision+1,"assetId",next.get("asset_id"))),"");
        db.insert("INSERT INTO live_event(room_id,kind,payload,user_id) VALUES(?,'state',?,NULL)",rid,JSON.toJSONString(map("changed",true,"presentationRevision",revision+1)));
        db.update("UPDATE live_room SET version=version+1 WHERE id=?",rid);
        return map("presentation",read(rid),"serverNow",db.now());
    }
    private static long number(Object raw,long min,long max) {
        try {long n=Long.parseLong(String.valueOf(raw));require(n>=min&&n<=max,"讲解参数超出范围");return n;}
        catch(NumberFormatException ex){throw new com.ruoyi.common.exception.ServiceException("讲解参数必须为整数");}
    }
}
