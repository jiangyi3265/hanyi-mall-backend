package com.ruoyi.auction.live;

import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Only called by the permission-protected back-office controller. */
@Service
public class LiveImageAppraisalAdmin {
    @Autowired LiveStore db;
    @Autowired LiveImageAppraisals images;
    @Autowired LiveAppraisals reports;
    @Autowired LiveCommerce commerce;
    @Autowired LiveService live;
    private static final String FROM=" FROM live_entry e JOIN live_image_appraisal a ON a.entry_id=e.id JOIN live_room r ON r.id=e.room_id LEFT JOIN auc_user u ON u.user_id=e.user_id LEFT JOIN auc_user x ON x.user_id=a.expert_user_id LEFT JOIN live_appraisal_report p ON p.entry_id=e.id";
    private static final String SELECT="SELECT e.id,e.room_id,e.status,e.amount,e.order_id,e.paid_at,e.ended_at,a.expert_user_id,a.urgency,a.deadline_at,a.claimed_at,r.title room_title,COALESCE(NULLIF(x.nickname,''),'未命名专家') expert_name,CONCAT(LEFT(COALESCE(NULLIF(u.nickname,''),'藏友'),1),'***') nickname,COALESCE(p.published_version,0) published_version";

    @Transactional(readOnly=true)
    public Map<String,Object> list(String status,int page) {
        live.available();require(page>=1&&page<=100000,"页码无效");
        require(List.of("pending","all","review_queue","reviewing","completed","payment_due","draft","cancelled","refunding","refunded").contains(status),"订单状态无效");
        List<Object> args=new ArrayList<>();String where=" WHERE e.kind='image'";
        if("pending".equals(status))where+=" AND e.status IN ('review_queue','reviewing')";
        else if(!"all".equals(status)){where+=" AND e.status=?";args.add(status);}
        long total=db.count("SELECT COUNT(*)"+FROM+where,args.toArray());
        args.add((page-1)*20);
        List<Map<String,Object>> rows=db.list(SELECT+FROM+where+" ORDER BY (e.status IN ('review_queue','reviewing')) DESC,(a.urgency='urgent') DESC,a.deadline_at,e.id DESC LIMIT 20 OFFSET ?",args.toArray());
        return map("rows",rows,"total",total,"pageNum",page,"now",db.now());
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> read(long eid) {
        Map<String,Object> e=images.lock(eid);images.reconcile(e);
        Map<String,Object> result=db.one(SELECT+FROM+" WHERE e.id=? AND e.kind='image'",eid);
        Map<String,Object> video=db.one("SELECT revision,duration_ms,(video_bytes IS NOT NULL) present FROM live_image_appraisal_video WHERE entry_id=?",eid);
        Map<String,Object> voice=db.one("SELECT revision,duration_ms,(voice_bytes IS NOT NULL) present FROM live_image_appraisal_voice WHERE entry_id=?",eid);
        result.put("video",video);result.put("voice",voice);return result;
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> claim(long eid,String actor) {
        Map<String,Object> e=images.lock(eid);images.reconcile(e);
        e=images.lock(eid);
        require(Set.of("review_queue","reviewing").contains(e.get("status")),"仅已付款待鉴定订单可由平台代处理");
        long oid=id(e.get("order_id"));
        Map<String,Object> order=commerce.orders.lockOrder(oid,id(e.get("user_id")));
        require(order!=null&&"pending_shipment".equals(order.get("status")),"订单付款状态异常或正在退款，不能接单");
        commerce.paymentGuard.requireFulfillmentAllowed(oid);
        if("review_queue".equals(e.get("status"))) {
            db.update("UPDATE live_entry SET status='reviewing' WHERE id=?",eid);
            db.update("UPDATE live_image_appraisal SET claimed_at=COALESCE(claimed_at,NOW(3)) WHERE entry_id=?",eid);
            Map<String,Object> assignment=db.one("SELECT expert_user_id FROM live_image_appraisal WHERE entry_id=?",eid);
            live.audit(id(e.get("room_id")),actor,"image_appraisal_admin_claim",eid,map("expertUserId",assignment.get("expert_user_id")),"");
        }
        return read(eid);
    }

    @Transactional(readOnly=true)
    public byte[] video(long eid) {
        reports.access(eid,null,true,false);
        Map<String,Object> row=db.one("SELECT video_bytes FROM live_image_appraisal_video WHERE entry_id=? AND video_bytes IS NOT NULL",eid);
        require(row!=null,"未上传视频");return (byte[])row.get("video_bytes");
    }

    @Transactional(readOnly=true)
    public byte[] voice(long eid) {
        reports.access(eid,null,true,false);
        Map<String,Object> row=db.one("SELECT voice_bytes FROM live_image_appraisal_voice WHERE entry_id=? AND voice_bytes IS NOT NULL",eid);
        require(row!=null,"未上传语音");return (byte[])row.get("voice_bytes");
    }
}
