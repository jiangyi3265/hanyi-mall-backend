package com.ruoyi.auction.live;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.file.FileUploadUtils;
import com.ruoyi.common.utils.file.MimeTypeUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Public room presentation, editable by its current host or authorized administrators. No remote asset fetching. */
@Service
public class LiveRoomDecoration {
    @Autowired LiveStore db;
    @Autowired AuctionAppService app;
    @Value("${live.enabled:false}") boolean enabled;
    private static final String FIELDS="background_url,background_x,background_y,title,title_en,title_x,title_y,title_size,title_color,version";

    public static Map<String,Object> defaults() {
        return map("background_url","","background_x",50,"background_y",50,"title","","title_en","",
                "title_x",50,"title_y",20,"title_size",24,"title_color","#FFFFFF","version",0L);
    }

    public Map<String,Object> read(long rid) {
        Map<String,Object> row=db.one("SELECT "+FIELDS+" FROM live_room_decoration WHERE room_id=?",rid);
        return row==null?defaults():row;
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(long rid,String token,Map<String,Object> body) {
        require(enabled,"直播功能尚未开放");
        Map<String,Object> user=app.requireUser(token);
        require("1".equals(String.valueOf(user.get("status"))),"账号已停用");
        long uid=id(user.get("userId"));
        return save(rid,uid,false,"user:"+uid,body);
    }

    /** Called only behind the administrative live-manage permission, never from app routes. */
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> saveAdmin(long rid,long administratorId,String operator,Map<String,Object> body) {
        require(enabled,"直播功能尚未开放");
        require(administratorId>0,"管理员账号无效");
        return save(rid,administratorId,true,"admin:"+text(operator,58,true),body);
    }

    private Map<String,Object> save(long rid,long uid,boolean admin,String actor,Map<String,Object> body) {
        // Keep the shared room-first lock order. Current reads prevent stale RR snapshots on retry.
        Map<String,Object> room=db.one("SELECT host_user_id,status FROM live_room WHERE id=? FOR UPDATE",rid);
        require(room!=null,"直播间不存在");
        require(admin||uid==id(room.get("host_user_id")),"仅本场主播可设置直播间布置");
        require(!"ended".equals(room.get("status"))&&!"cancelled".equals(room.get("status")),"已结束或归档场次不可修改");
        Map<String,Object> before=db.one("SELECT "+FIELDS+" FROM live_room_decoration WHERE room_id=? FOR UPDATE",rid);
        boolean exists=before!=null;
        if(before==null)before=defaults();
        long expected=version(body.get("version"));
        require(expected==version(before.get("version")),"布置已更新，请刷新后重试");
        Map<String,Object> next=map("background_url",background(body.getOrDefault("background_url",before.get("background_url"))),
                "background_x",integer(body.getOrDefault("background_x",before.get("background_x")),0,100),
                "background_y",integer(body.getOrDefault("background_y",before.get("background_y")),0,100),
                "title",plain(body.getOrDefault("title",before.get("title")),80),
                "title_en",plain(body.getOrDefault("title_en",before.get("title_en")),120),
                "title_x",integer(body.getOrDefault("title_x",before.get("title_x")),0,100),
                "title_y",integer(body.getOrDefault("title_y",before.get("title_y")),0,100),
                "title_size",integer(body.getOrDefault("title_size",before.get("title_size")),16,40),
                "title_color",color(body.getOrDefault("title_color",before.get("title_color"))),"version",expected+1);
        Object[] values={next.get("background_url"),next.get("background_x"),next.get("background_y"),next.get("title"),next.get("title_en"),next.get("title_x"),next.get("title_y"),next.get("title_size"),next.get("title_color"),expected+1,uid,rid};
        if(exists)db.update("UPDATE live_room_decoration SET background_url=?,background_x=?,background_y=?,title=?,title_en=?,title_x=?,title_y=?,title_size=?,title_color=?,version=?,updated_by=?,updated_at=CURRENT_TIMESTAMP(3) WHERE room_id=?",values);
        else db.update("INSERT INTO live_room_decoration(background_url,background_x,background_y,title,title_en,title_x,title_y,title_size,title_color,version,updated_by,room_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",values);
        db.insert("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) VALUES(?,?,?,?,?,?)",rid,actor,"room_decoration",rid,JSON.toJSONString(next),"");
        db.insert("INSERT INTO live_event(room_id,kind,payload,user_id) VALUES(?,'state',?,NULL)",rid,JSON.toJSONString(map("changed",true,"decorationVersion",expected+1)));
        // LiveStore publishes its room-change signal only through the existing after-commit transport.
        db.update("UPDATE live_room SET version=version+1 WHERE id=?",rid);
        return next;
    }

    private static long version(Object value) {
        try {long n=Long.parseLong(String.valueOf(value));require(n>=0&&n<Long.MAX_VALUE,"布置版本无效");return n;}
        catch(NumberFormatException ex){throw new ServiceException("布置版本无效");}
    }

    private static String plain(Object raw,int limit) {
        String value=text(raw,limit,false);
        require(value.indexOf('<')<0&&value.indexOf('>')<0&&value.chars().noneMatch(c->Character.isISOControl(c)&&c!='\r'&&c!='\n'),"标题请填写纯文本");
        return value;
    }

    private static String color(Object raw) {
        String value=text(raw,7,true);
        require(value.matches("#[0-9a-fA-F]{6}"),"标题颜色格式无效");
        return value.toUpperCase(Locale.ROOT);
    }

    static String background(Object raw) {
        String value=text(raw,255,false);
        if(value.isEmpty())return value;
        // uploadImage returns this relative fileName, including real Unicode or spaces in the filename.
        require(value.startsWith("/profile/upload/")&&!value.matches("(?s).*[\\p{Cntrl}\\\\%?#<>:\"|*].*"),"请使用已上传的本地背景图片");
        String relative=value.substring("/profile/upload/".length());
        for(String part:relative.split("/",-1))require(!part.isEmpty()&&!".".equals(part)&&!"..".equals(part),"背景图片路径无效");
        int dot=relative.lastIndexOf('.');
        require(dot>0&&FileUploadUtils.isAllowedExtension(relative.substring(dot+1),MimeTypeUtils.IMAGE_EXTENSION),"背景仅支持图片文件");
        try {
            Path base=Paths.get(RuoYiConfig.getUploadPath()).toRealPath();
            Path file=base.resolve(relative).normalize().toRealPath();
            require(file.startsWith(base)&&Files.isRegularFile(file),"背景图片不存在或路径无效");
            require(Files.size(file)>0&&Files.size(file)<=FileUploadUtils.IMAGE_MAX_SIZE,"背景图片不能超过10MB");
            try(InputStream input=Files.newInputStream(file)) {
                require(FileUploadUtils.hasAllowedImageSignature(input.readNBytes(16)),"背景图片内容无效");
            }
            return value;
        } catch(IOException|java.nio.file.InvalidPathException ex) {throw new ServiceException("背景图片不存在或路径无效");}
    }
}
