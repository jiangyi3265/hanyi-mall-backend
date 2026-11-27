package com.ruoyi.auction.service;

import java.util.*;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.live.LiveStore;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class WechatNoticeDelivery {
    private final LiveStore db;
    private final TransactionTemplate tx;
    private final WechatNoticeClient client;
    private final WechatNoticeMessage messages;

    public WechatNoticeDelivery(LiveStore db, PlatformTransactionManager transactions, WechatNoticeClient client) {
        this.db=db;
        this.tx=new TransactionTemplate(transactions);
        this.client=client;
        this.messages=new WechatNoticeMessage(db);
    }

    private static final String ACTIVE=" JOIN auc_feature_config c ON c.id=1 AND JSON_EXTRACT(c.payload,'$.wechatEnabled')=CAST('true' AS JSON) "+
            "AND b.appid=JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.wechatAppId')) AND e.template_id=JSON_UNQUOTE(JSON_EXTRACT(c.payload,CONCAT('$.templates.',e.event_type))) ";

    @Scheduled(initialDelay=30000,fixedDelay=10000)
    public void dispatch() {
        if(!client.configured(client.account())) return;
        for(int n=0;n<16;n++) {
            Map<String,Object> claim=tx.execute(s -> claim());
            if(claim==null) return;
            tx.executeWithoutResult(s -> deliver(claim));
        }
    }

    private Map<String,Object> claim() {
        Map<String,Object> e=db.one("SELECT e.id,e.attempts,e.event_type,e.template_id,c.revision FROM auc_wechat_notice_event e JOIN auc_wechat_notice_binding b ON b.id=e.binding_id "+
                ACTIVE+" WHERE b.appid=? AND e.status IN ('pending','sending') AND e.due_at<=NOW(3) ORDER BY e.due_at,e.id LIMIT 1 FOR UPDATE OF e SKIP LOCKED",client.account());
        if(e==null) return null;
        long id=((Number)e.get("id")).longValue();
        // Commit the first attempt and its lease before any outbound request, including on process restart.
        db.update("UPDATE auc_wechat_notice_event SET last_code=IF(event_type='supportHandoff' AND attempts=0 AND first_attempt IS NULL AND last_code IS NULL,CONCAT('CLAIM:',?),last_code),"+
                "status='sending',attempts=attempts+1,first_attempt=COALESCE(first_attempt,NOW(3)),due_at=DATE_ADD(NOW(3),INTERVAL 60 SECOND) WHERE id=?",
                e.get("revision"),id);
        return e;
    }

    private void deliver(Map<String,Object> claim) {
        long id=((Number)claim.get("id")).longValue();
        Map<String,Object> e=db.one("SELECT e.*,b.openid,b.user_id, TIMESTAMPDIFF(SECOND,e.first_attempt,NOW(3)) age, "+
                "TIMESTAMPDIFF(HOUR,e.occurred_at,NOW(3)) hours FROM auc_wechat_notice_event e JOIN auc_wechat_notice_binding b ON b.id=e.binding_id "+
                ACTIVE+" WHERE e.id=? AND b.appid=? AND e.status='sending' FOR UPDATE OF e,b",id,client.account());
        boolean firstSupportClaim="supportHandoff".equals(claim.get("event_type")) && ((Number)claim.get("attempts")).intValue()==0;
        if(e==null || (firstSupportClaim && ((Number)e.get("age")).longValue()>=510)) {
            if(firstSupportClaim) {
                // Only the owner of the first claim knows no provider call was made. Release its unused lease.
                // A different template is eligible only across uninterrupted saves on the same active binding.
                db.update("UPDATE auc_wechat_notice_event e JOIN auc_wechat_notice_binding b ON b.id=e.binding_id "+
                        "LEFT JOIN auc_feature_config c ON c.id=1 AND e.last_code=CONCAT('CLAIM:',c.revision) "+
                        "AND c.payload->'$.wechatEnabled'=CAST('true' AS JSON) AND b.appid=c.payload->>'$.wechatAppId' "+
                        "AND b.user_id=c.payload->>'$.supportHandoffRecipient' AND CHAR_LENGTH(c.payload->>'$.templates.supportHandoff') BETWEEN 10 AND 128 "+
                        "SET e.template_id=COALESCE(CONVERT(c.payload->>'$.templates.supportHandoff' USING ascii) COLLATE ascii_bin,e.template_id), "+
                        "e.status='pending',e.attempts=0,e.first_attempt=NULL,e.last_code=NULL,e.due_at=NOW(3) "+
                        "WHERE e.id=? AND e.status='sending' AND e.attempts=1 AND e.template_id=? AND e.last_code LIKE 'CLAIM:%'",
                        id,claim.get("template_id"));
            }
            return;
        }
        if(((Number)e.get("attempts")).intValue()!=((Number)claim.get("attempts")).intValue()+1) return;
        if(((Number)e.get("age")).longValue()>=510 || ((Number)e.get("attempts")).intValue()>5) {
            finish(id,"review","RETRY_WINDOW",null);
            return;
        }
        if(((Number)e.get("hours")).intValue()>=24) { finish(id,"skipped","STALE",null); return; }
        String event=String.valueOf(e.get("event_type"));
        long source=((Number)e.get("source_id")).longValue();
        String occurrence=String.valueOf(e.get("occurrence"));
        // A later handoff to the same recipient covers the pending manual inquiry.
        // A handoff requested after an accepted notice is still delivered in its own right.
        if("supportHandoff".equals(event) && occurrence.startsWith("msg-") &&
                db.count("SELECT COUNT(*) FROM auc_wechat_notice_event h JOIN auc_support_thread t ON t.user_id=h.source_id "+
                        "AND t.state='waiting' AND h.occurrence=CAST(t.state_version AS CHAR) "+
                        "WHERE h.binding_id=? AND h.event_type='supportHandoff' AND h.source_id=? "+
                        "AND ((h.template_id=? AND h.status IN ('pending','sending')) OR "+WechatStaffNotices.HANDOFF_MAY_HAVE_REACHED_WECHAT+") AND h.id>?",
                        e.get("binding_id"),source,e.get("template_id"),id)>0) {
            finish(id,"skipped","NO_LONGER_CURRENT",null);
            return;
        }
        Map<String,Object> row=messages.current(event,source,((Number)e.get("user_id")).longValue(),occurrence,id);
        if(row==null) { finish(id,"skipped","NO_LONGER_CURRENT",null); return; }
        try {
            String templateId=String.valueOf(e.get("template_id"));
            JSONObject definition=client.definition(templateId);
            String body=definition.getString("content");
            if(body==null) throw new WechatNoticeClient.Failure("TEMPLATE_FORMAT");
            JSONObject message=JSONObject.of("touser",e.get("openid"),"template_id",templateId,
                    "client_msg_id","hy-notice-"+id+"-"+e.get("binding_id"),
                    "url",destination(event,source,occurrence,row),
                    "data",WechatNoticeMessage.data(body,row));
            finish(id,"accepted",null,client.send(message));
        } catch(WechatNoticeClient.Failure error) {
            if(Arrays.asList("-1","40001","40014","42001","NETWORK_OR_RESPONSE","UNKNOWN_RECEIPT").contains(error.code) || error.code.startsWith("HTTP_5")) {
                db.update("UPDATE auc_wechat_notice_event SET status='pending',last_code=?,due_at=DATE_ADD(NOW(3),INTERVAL 30 SECOND) WHERE id=?",error.code,id);
            } else {
                finish(id,"43004".equals(error.code)?"skipped":"review",error.code,null);
            }
        }
    }

    private String destination(String event,long source,String occurrence,Map<String,Object> row) {
        String site="https://www.hanyipaimai.com";
        if("supportHandoff".equals(event)) return site+"/admin/auction/support";
        if("sellerOrderPaid".equals(event) && "official".equals(occurrence)) return site+"/admin/auction/platform-shop";
        return site+"/#/"+WechatNoticeMessage.page(event,source,row);
    }

    private void finish(long id,String status,String reason,String providerId) {
        db.update("UPDATE auc_wechat_notice_event SET status=?,last_code=?,provider_id=? WHERE id=?",status,reason,providerId,id);
    }
}
