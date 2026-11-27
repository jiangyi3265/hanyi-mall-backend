package com.ruoyi.auction.live;

import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Published texts are immutable. Revisions replace publication, never rewrite old consent. */
@Service
public class LiveAgreements {
    @Autowired LiveStore db;
    public List<Map<String,Object>> admin(){return db.list("SELECT * FROM live_agreement ORDER BY id DESC LIMIT 200");}
    static String version(List<Map<String,Object>> docs){StringBuilder v=new StringBuilder("live");for(Map<String,Object>d:docs)v.append('-').append(d.get("id"));return v.toString();}
    @Transactional(readOnly=true)
    public Map<String,Object> bundle(){List<Map<String,Object>> docs=db.list("SELECT id,kind,title,title_en,content,content_en,published_at FROM live_agreement WHERE state='published' ORDER BY kind");return map("ready",docs.size()==3,"version",version(docs),"documents",docs);}
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> draft(Map<String,Object>b,String actor){
        String kind=text(b.get("kind"),16,true);require(Arrays.asList("auction","appraisal","privacy").contains(kind),"协议类型无效");
        long id=db.insert("INSERT INTO live_agreement(kind,title,title_en,content,content_en,operator) VALUES(?,?,?,?,?,?)",kind,text(b.get("title"),120,true),text(b.get("title_en"),160,true),text(b.get("content"),18000,true),text(b.get("content_en"),18000,true),actor);
        return db.one("SELECT * FROM live_agreement WHERE id=?",id);
    }
    @Transactional(rollbackFor=Exception.class)
    public void publish(long id,String actor){
        db.one("SELECT id FROM live_settings WHERE id=1 FOR UPDATE");
        Map<String,Object> doc=db.one("SELECT * FROM live_agreement WHERE id=? FOR UPDATE",id);require(doc!=null&&"draft".equals(doc.get("state")),"只能发布未生效草稿");
        db.update("UPDATE live_agreement SET state='archived' WHERE kind=? AND state='published'",doc.get("kind"));
        db.update("UPDATE live_agreement SET state='published',operator=?,published_at=CURRENT_TIMESTAMP(3) WHERE id=?",actor,id);
        db.update("UPDATE live_room SET version=version+1 WHERE status IN ('preview','live')");
        db.insert("INSERT INTO live_audit(room_id,actor,action,subject_id,detail) VALUES(0,?,'publish_agreement',?,'{}')",actor,id);
    }
    public void accept(long uid,String context,Object version,boolean accepted){
        require(accepted,"请阅读并同意服务协议与隐私政策");
        List<Map<String,Object>> docs=db.list("SELECT id,kind FROM live_agreement WHERE state='published' ORDER BY kind FOR SHARE");
        require(docs.size()==3,"直播服务协议尚未发布，请稍后再试");require(version(docs).equals(version),"协议版本已更新，请刷新后重新阅读并确认");
        for(Map<String,Object>d:docs)if("privacy".equals(d.get("kind"))||("auction".equals(context)?"auction":"appraisal".equals(context)?"appraisal":"").equals(d.get("kind")))
            db.update("INSERT IGNORE INTO live_agreement_acceptance(user_id,agreement_id,context) VALUES(?,?,?)",uid,d.get("id"),context);
    }
}
