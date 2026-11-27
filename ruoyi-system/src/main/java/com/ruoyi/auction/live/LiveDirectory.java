package com.ruoyi.auction.live;

import java.util.*;
import com.alibaba.fastjson2.JSON;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Public display metadata. Category assignment never grants transaction permissions. */
@Service
public class LiveDirectory {
    @Autowired LiveStore db;
    @org.springframework.beans.factory.annotation.Value("${live.enabled:false}") boolean enabled;
    @Autowired CommerceFeatureConfig features;
    @Autowired LiveImageAppraisalSettings imageSettings;
    public static final Set<String> MODES=Set.of("auction","appraisal","shop","general");
    public static final String CATEGORY="COALESCE(d.category_key,CASE WHEN r.mode='general' THEN 'chat' ELSE r.mode END)";
    static Map<String,Object> category(String key,String name,String en,String mode,int sort){return map("key",key,"name",name,"nameEn",en,"mode",mode,"sort",sort,"enabled",true);}
    static Map<String,Object> defaults(){
        List<Map<String,Object>> c=new ArrayList<>();
        String[][] rows={{"all","全类","All","all"},{"shop","卖货","Shopping","shop"},{"appraisal","鉴宝","Appraisal","appraisal"},{"auction","竞拍","Auctions","auction"},{"emotion","情绪","Companionship","general"},{"chat","聊天","Chat","general"},{"talent","才艺","Talent","general"},{"education","在线教育","Education","general"},{"domestic","家政服务","Home services","general"},{"eldercare","养老护理","Elder care","general"},{"concierge","万事通服务","Everyday help","general"},{"government","政企服务","Business & public services","general"},{"recommended","推荐","Recommended","recommended"}};
        for(int i=0;i<rows.length;i++)c.add(category(rows[i][0],rows[i][1],rows[i][2],rows[i][3],i*10));
        return map("categories",c,"labels",new LinkedHashMap<>());
    }
    public Map<String,Object> read(){return read(false);}
    Map<String,Object> read(boolean lock){Map<String,Object> row=db.one("SELECT revision,payload FROM live_directory_config WHERE id=1"+(lock?" FOR UPDATE":""));require(row!=null,"直播分类配置尚未初始化");Map<String,Object> result=defaults();result.putAll(JSON.parseObject(String.valueOf(row.get("payload"))));result.put("revision",row.get("revision"));return result;}
    @SuppressWarnings("unchecked") List<Map<String,Object>> categories(){return (List<Map<String,Object>>)read().get("categories");}
    @SuppressWarnings("unchecked") List<Map<String,Object>> lockedCategories(){return (List<Map<String,Object>>)read(true).get("categories");}
    static String plain(Object value,int max,boolean required){String s=text(value,max,required);require(!s.contains("<")&&!s.contains(">")&&!s.contains("\u0000"),"文案仅支持纯文本");return s;}
    @SuppressWarnings("unchecked")
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(Map<String,Object> body,String actor){
        Map<String,Object> previous=read(true);int revision=integer(body.get("revision"),0,Integer.MAX_VALUE-1);require(String.valueOf(revision).equals(String.valueOf(previous.get("revision"))),"配置已被其他管理员修改，请刷新后重试");
        require(body.get("categories") instanceof List,"分类格式无效");List<?> raw=(List<?>)body.get("categories");require(raw.size()>=5&&raw.size()<=100,"分类数量须为5至100个");
        Map<String,Map<String,Object>> before=new HashMap<>();for(Map<String,Object> c:(List<Map<String,Object>>)previous.get("categories"))before.put(c.get("key").toString(),c);
        Set<String> keys=new HashSet<>();List<Map<String,Object>> clean=new ArrayList<>();
        for(Object value:raw){require(value instanceof Map,"分类格式无效");Map<?,?> c=(Map<?,?>)value;String key=text(c.get("key"),40,true),mode=text(c.get("mode"),16,true);require(key.matches("[a-z][a-z0-9_-]{0,39}")&&keys.add(key),"分类标识无效或重复");boolean virtual=Set.of("all","recommended").contains(key);require(virtual?key.equals(mode):MODES.contains(mode),"分类模式无效");require(c.get("enabled") instanceof Boolean,"分类开关无效");boolean enabled=Boolean.TRUE.equals(c.get("enabled"));require(!virtual||enabled,"全类和推荐导航不可关闭");
            if(before.containsKey(key)&&!mode.equals(before.get(key).get("mode")))require(db.count("SELECT COUNT(*) FROM live_room r LEFT JOIN live_room_directory d ON d.room_id=r.id WHERE "+CATEGORY+"=?",key)==0,"已被直播间使用的分类不可更改模式，请新建分类");
            clean.add(map("key",key,"name",plain(c.get("name"),40,true),"nameEn",plain(c.get("nameEn"),80,true),"mode",mode,"sort",integer(c.get("sort"),0,100000),"enabled",enabled));}
        require(keys.containsAll(before.keySet()),"已有分类不可删除，可关闭分类展示");
        clean.sort(Comparator.comparingInt(c->((Number)c.get("sort")).intValue()));
        require(body.get("labels") instanceof Map,"文案格式无效");Map<?,?> labels=(Map<?,?>)body.get("labels");require(labels.size()<=2000,"文案数量过多");Map<String,Object> copy=new LinkedHashMap<>();
        for(Map.Entry<?,?> e:labels.entrySet()){String key=plain(e.getKey(),1000,true);require(e.getValue() instanceof Map,"文案内容格式无效");Map<?,?> l=(Map<?,?>)e.getValue();String zh=plain(l.get("zh"),1500,false),en=plain(l.get("en"),2000,false);if(!zh.isEmpty()||!en.isEmpty())copy.put(key,map("zh",zh,"en",en));}
        Map<String,Object> payload=map("categories",clean,"labels",copy);String json=JSON.toJSONString(payload);require(json.length()<=1000000,"文案配置内容过长");
        db.update("UPDATE live_directory_config SET payload=?,revision=revision+1,updated_by=? WHERE id=1",json,text(actor,64,true));db.insert("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) VALUES(0,?,'directory_config',1,?,'')",actor,JSON.toJSONString(map("revision",revision+1,"categories",clean.size(),"labels",copy.size())));return read();
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> publicConfig(){Map<String,Object> r=read();List<Map<String,Object>> enabled=new ArrayList<>();for(Map<String,Object> c:(List<Map<String,Object>>)r.get("categories"))if(yes(c.get("enabled")))enabled.add(c);r.put("categories",enabled);return r;}
    String resolve(Object value,String mode){String key=text(value,40,false);if(key.isEmpty())key="general".equals(mode)?"chat":mode;for(Map<String,Object> c:lockedCategories())if(key.equals(c.get("key"))){require(yes(c.get("enabled")),"该分类已关闭，请选择其他分类");require(mode.equals(c.get("mode")),"分类与业务模式不一致");return key;}throw new com.ruoyi.common.exception.ServiceException("直播分类不存在");}
    void assign(long rid,String mode,Map<String,Object> body,Map<String,Object> before){Object requested=body.getOrDefault("categoryKey",before.get("categoryKey"));String key=String.valueOf(requested);if(!Objects.equals(requested,before.get("categoryKey"))||!Objects.equals(mode,before.get("mode")))key=resolve(requested,mode);boolean recommended=body.containsKey("recommended")?yes(body.get("recommended")):yes(before.get("recommended"));db.update("INSERT INTO live_room_directory(room_id,category_key,recommended) VALUES(?,?,?) ON DUPLICATE KEY UPDATE category_key=VALUES(category_key),recommended=VALUES(recommended)",rid,key,recommended);}
    void decorate(Map<String,Object> room){Map<String,Object> meta=db.one("SELECT category_key categoryKey,recommended FROM live_room_directory WHERE room_id=?",room.get("id"));room.put("plazaHidden",db.count("SELECT COUNT(*) FROM live_plaza_hidden WHERE room_id=?",room.get("id"))>0);room.put("categoryKey",meta==null?("general".equals(room.get("mode"))?"chat":room.get("mode")):meta.get("categoryKey"));room.put("recommended",meta!=null&&yes(meta.get("recommended")));}
    List<Map<String,Object>> rooms(boolean admin,String category,String keyword){
        String key=text(category,40,false),q=plain(keyword,100,false);List<Object> params=new ArrayList<>();String where=" WHERE 1=1";
        if(!admin){where+=" AND NOT EXISTS(SELECT 1 FROM live_plaza_hidden h WHERE h.room_id=r.id) AND "+LiveShop.publicRooms("r");List<String> active=new ArrayList<>();for(Map<String,Object> c:categories())if(yes(c.get("enabled"))&&MODES.contains(c.get("mode")))active.add(c.get("key").toString());if(active.isEmpty())return Collections.emptyList();where+=" AND "+CATEGORY+" IN ("+String.join(",",Collections.nCopies(active.size(),"?"))+")";params.addAll(active);}
        if(!key.isEmpty()&&!"all".equals(key)){if("recommended".equals(key))where+=" AND d.recommended=1";else{where+=" AND "+CATEGORY+"=?";params.add(key);}}
        if(!q.isEmpty()){where+=" AND (LOCATE(?,r.title)>0 OR LOCATE(?,r.title_en)>0)";params.add(q);params.add(q);}
        return db.list("SELECT r.id,r.title,r.title_en,r.mode,r.status,r.cover,r.started_at,r.ended_at,"+CATEGORY+" categoryKey,COALESCE(d.recommended,0) recommended,"+LiveShop.publicCount("r")+" shopCount,UNIX_TIMESTAMP(s.planned_at)*1000 planned_ms FROM live_room r LEFT JOIN live_schedule s ON s.room_id=r.id LEFT JOIN live_room_directory d ON d.room_id=r.id"+where+" ORDER BY "+(admin?"":"CASE r.status WHEN 'live' THEN 0 WHEN 'preview' THEN 1 ELSE 2 END,")+"r.id DESC LIMIT 100",params.toArray());
    }
    public Map<String,Object> manageCards(String list,String keyword,int page){
        require(page>0&&page<=100000,"页码无效");
        require(Set.of("experts","recommended","candidates").contains(list),"目录不存在");
        String q=plain(keyword,100,false);
        String from=" FROM live_room r LEFT JOIN live_room_directory d ON d.room_id=r.id LEFT JOIN live_expert_directory_hidden h ON h.room_id=r.id";
        String where=" WHERE (LOCATE(?,r.title)>0 OR LOCATE(?,r.title_en)>0 OR CAST(r.id AS CHAR)=?)";
        if("experts".equals(list))where+=" AND r.mode='appraisal' AND r.status IN ('preview','live')";
        if("recommended".equals(list))where+=" AND d.recommended=1";
        if("candidates".equals(list))where+=" AND COALESCE(d.recommended,0)=0 AND r.status IN ('preview','live')";
        String order=" ORDER BY CASE r.status WHEN 'live' THEN 0 WHEN 'preview' THEN 1 ELSE 2 END,r.id DESC";
        List<Map<String,Object>> rows=db.list("SELECT r.id,r.title,r.status,(h.room_id IS NOT NULL) hidden,COALESCE(d.recommended,0) recommended"+from+where+order+" LIMIT 20 OFFSET ?",q,q,q,(page-1)*20);
        return map("rows",rows,"total",db.count("SELECT COUNT(*)"+from+where,q,q,q));
    }
    @Transactional(rollbackFor=Exception.class)
    public void setCard(long rid,String list,boolean visible,String actor){
        Map<String,Object> r=db.one("SELECT mode FROM live_room WHERE id=? FOR UPDATE",rid);
        require(r!=null,"直播间不存在");
        if("experts".equals(list)){
            require("appraisal".equals(r.get("mode")),"仅鉴宝直播间有专家目录卡片");
            if(visible)db.update("DELETE FROM live_expert_directory_hidden WHERE room_id=?",rid);
            else db.update("INSERT IGNORE INTO live_expert_directory_hidden(room_id) VALUES(?)",rid);
        }else{
            require("recommended".equals(list),"目录不存在");
            String mode=r.get("mode").toString();
            db.update("INSERT INTO live_room_directory(room_id,category_key,recommended) VALUES(?,?,?) ON DUPLICATE KEY UPDATE recommended=VALUES(recommended)",rid,"general".equals(mode)?"chat":mode,visible);
        }
        db.insert("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) VALUES(?,?,'directory_card',?,?, '')",rid,actor,rid,JSON.toJSONString(map("list",list,"visible",visible)));
    }
    public Map<String,Object> experts(int page,String keyword){
        require(page>=1&&page<=100000,"页码无效");if(!enabled)return map("rows",Collections.emptyList(),"total",0,"pageNum",page);String q=plain(keyword,100,false);Map<String,Object> c=features.read();
        String from=" FROM live_room r JOIN auc_user u ON u.user_id=r.host_user_id AND u.status=1 LEFT JOIN live_expert_profile p ON p.expert_user_id=r.host_user_id WHERE NOT EXISTS (SELECT 1 FROM live_expert_directory_hidden h WHERE h.room_id=r.id) AND r.mode='appraisal' AND r.status IN ('preview','live') AND (?='' OR LOCATE(?,r.title)>0 OR LOCATE(?,r.title_en)>0 OR LOCATE(?,COALESCE(p.introduction,''))>0)";
        List<Map<String,Object>> rows=db.list("SELECT r.id roomId,r.title,r.title_en titleEn,r.cover,COALESCE(p.introduction,'') introduction,COALESCE(p.images,'[]') images"+from+" ORDER BY r.id DESC LIMIT 20 OFFSET ?",q,q,q,q,(page-1)*20);
        boolean enabled=Boolean.TRUE.equals(c.get("imageAppraisalEnabled"));for(Map<String,Object> r:rows){r.put("images",JSON.parseArray(r.get("images").toString(),String.class));r.put("normal",map("enabled",enabled,"price",c.get("normalPrice"),"responseSeconds",86400));r.put("urgent",map("enabled",enabled&&imageSettings.urgentAccepting(id(r.get("roomId")),false),"price",c.get("urgentPrice"),"responseSeconds",1800));}
        return map("rows",rows,"total",db.count("SELECT COUNT(*)"+from,q,q,q,q),"pageNum",page);
    }
}
