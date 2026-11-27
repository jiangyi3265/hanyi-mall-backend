package com.ruoyi.auction.service;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.live.CommerceFeatureConfig;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.common.exception.ServiceException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.require;

@Service
public class WechatStaffNotices {
    private final LiveStore db;
    private final WechatNoticeClient client;
    private static final Map<String,String> EVENTS = Map.of("officialOrderRecipient","sellerOrderPaid","supportHandoffRecipient","supportHandoff");
    private static final String EXPIRED = "二维码已过期，请管理员重新生成";
    private static final String USED = "二维码已使用，请管理员重新生成";
    private static final String STATE = "CASE WHEN claimed_by IS NOT NULL THEN 'used' WHEN expires_at>NOW(3) THEN 'pending' ELSE 'expired' END";
    static final String HANDOFF_MAY_HAVE_REACHED_WECHAT = "(h.status='accepted' OR (h.attempts>0 AND "+
            "(h.status IN ('pending','sending') OR h.last_code='RETRY_WINDOW')))";
    public WechatStaffNotices(LiveStore db, WechatNoticeClient client) {
        this.db=db;
        this.client=client;
    }

    // SupportService owns the thread lock. Key each batch by its first unanswered,
    // unread customer message so concurrent sends and HTTP retries share one notice.
    void queueUnreadInquiry(long userId) {
        queueInquiry(userId,null);
    }

    void queueWaitingInquiry(long userId,long messageId) {
        queueInquiry(userId,messageId);
    }

    private void queueInquiry(long userId,Long waitingMessageId) {
        if(!client.configured(client.account())) return;
        List<Object> args=new ArrayList<>(Arrays.asList(userId,client.account()));
        String waitingFilter="";
        if(waitingMessageId!=null) {
            // The open handoff covers subsequent messages until the agent has read the previous batch.
            waitingFilter="AND NOT EXISTS(SELECT 1 FROM auc_wechat_notice_event h WHERE h.binding_id=b.id "+
                    "AND h.source_id=t.user_id AND h.event_type='supportHandoff' AND h.occurrence=CAST(t.state_version AS CHAR) "+
                    "AND ((h.template_id=c.payload->>'$.templates.supportHandoff' AND h.status IN ('pending','sending')) OR "+
                    "("+HANDOFF_MAY_HAVE_REACHED_WECHAT+" AND EXISTS(SELECT 1 FROM auc_support_message earlier WHERE earlier.user_id=t.user_id "+
                    "AND earlier.sender_role='user' AND earlier.message_id>t.admin_read_id AND earlier.message_id<?)))) ";
            args.add(waitingMessageId);
        }
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id) "+
                "SELECT b.id,'supportHandoff',t.user_id,CONCAT('msg-',m.message_id),c.payload->>'$.templates.supportHandoff' "+
                "FROM auc_support_thread t JOIN auc_feature_config c ON c.id=1 "+
                "JOIN auc_wechat_notice_binding b ON b.appid=c.payload->>'$.wechatAppId' AND b.user_id=c.payload->>'$.supportHandoffRecipient' "+
                "JOIN auc_support_message m ON m.message_id=(SELECT first_msg.message_id FROM auc_support_message first_msg "+
                "WHERE first_msg.user_id=t.user_id AND first_msg.sender_role='user' AND first_msg.message_id>GREATEST(t.admin_read_id, "+
                "COALESCE((SELECT MAX(reply.message_id) FROM auc_support_message reply WHERE reply.user_id=t.user_id AND reply.sender_role IN ('admin','ai')),0)) "+
                "ORDER BY first_msg.message_id LIMIT 1) WHERE t.user_id=? AND b.appid=? "+
                "AND c.payload->'$.wechatEnabled'=CAST('true' AS JSON) AND CHAR_LENGTH(c.payload->>'$.templates.supportHandoff') BETWEEN 10 AND 128 "+
                waitingFilter+"ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id",args.toArray());
    }

    // Reading one page can leave part of the same batch unread.
    void advanceUnreadInquiry(long userId,long previousRead,long readThrough) {
        if(!client.configured(client.account())) return;
        Map<String,Object> batch=db.one("SELECT h.id,h.status,h.attempts,h.last_code,h.template_id,cfg.payload->>'$.templates.supportHandoff' currentTemplate, "+
                "next_msg.message_id remaining FROM auc_feature_config cfg "+
                "JOIN auc_wechat_notice_binding b ON b.appid=cfg.payload->>'$.wechatAppId' "+
                "AND b.user_id=cfg.payload->>'$.supportHandoffRecipient' "+
                "JOIN auc_wechat_notice_event h ON h.binding_id=b.id "+
                "JOIN auc_support_message anchor ON anchor.user_id=h.source_id "+
                "AND h.occurrence=CONCAT('msg-',anchor.message_id) "+
                "JOIN auc_support_message next_msg ON next_msg.message_id=(SELECT MIN(m.message_id) FROM auc_support_message m "+
                "WHERE m.user_id=? AND m.sender_role='user' AND m.message_id>?) "+
                "WHERE cfg.id=1 AND h.event_type='supportHandoff' AND h.source_id=? "+
                "AND ((h.template_id=cfg.payload->>'$.templates.supportHandoff' AND h.status IN ('pending','sending')) "+
                "OR "+HANDOFF_MAY_HAVE_REACHED_WECHAT+" OR h.last_code='READ_BATCH_COVERED' OR h.last_code LIKE 'COVER:%') "+
                "AND anchor.message_id>? AND anchor.message_id<=? "+
                "AND NOT EXISTS(SELECT 1 FROM auc_support_message reply WHERE reply.user_id=h.source_id "+
                "AND reply.sender_role IN ('admin','ai') AND reply.message_id>anchor.message_id) "+
                "ORDER BY anchor.message_id DESC LIMIT 1 FOR UPDATE OF h",
                userId,readThrough,userId,previousRead,readThrough);
        if(batch==null) return;
        String occurrence="msg-"+batch.get("remaining");
        if(Objects.equals(batch.get("template_id"),batch.get("currentTemplate")) &&
                "pending".equals(batch.get("status")) && ((Number)batch.get("attempts")).intValue()==0) {
            // The ticket may move only until the first attempt has been committed.
            db.update("UPDATE auc_wechat_notice_event e LEFT JOIN auc_wechat_notice_event existing "+
                    "ON existing.binding_id=e.binding_id AND existing.event_type=e.event_type AND existing.source_id=e.source_id "+
                    "AND existing.occurrence=? SET e.occurrence=? WHERE e.id=? AND existing.id IS NULL AND e.status IN ('pending','sending')",
                    occurrence,occurrence,batch.get("id"));
        } else {
            // A terminal marker reserves the next unread anchor without changing the delivery receipt or issuing another send.
            String marker=Objects.toString(batch.get("last_code"),"");
            if (!marker.startsWith("COVER:"))
                marker=Set.of("pending","sending").contains(batch.get("status")) ? "COVER:"+batch.get("id") : "READ_BATCH_COVERED";
            db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id,status,last_code) "+
                    "SELECT h.binding_id,h.event_type,h.source_id,?,h.template_id,'skipped',? "+
                    "FROM auc_wechat_notice_event h WHERE h.id=? ON DUPLICATE KEY UPDATE "+
                    "last_code=IF(auc_wechat_notice_event.status='pending' AND auc_wechat_notice_event.attempts=0,?,auc_wechat_notice_event.last_code),"+
                    "status=IF(auc_wechat_notice_event.last_code='READ_BATCH_COVERED' OR auc_wechat_notice_event.last_code LIKE 'COVER:%','skipped',auc_wechat_notice_event.status)",
                    occurrence,marker,batch.get("id"),marker);
        }
    }

    private String event(String role) {
        require(EVENTS.containsKey(role),"通知角色无效");
        return EVENTS.get(role);
    }

    private Map<String,Object> config(boolean lock) {
        Map<String,Object> row=db.one("SELECT payload,revision FROM auc_feature_config WHERE id=1"+(lock?" FOR UPDATE":""));
        require(row!=null,"业务配置尚未初始化");
        return row;
    }

    @Transactional
    public Map<String,Object> issue(String role,long admin) {
        event(role);
        JSONObject cfg=JSONObject.parseObject(config(true).get("payload").toString());
        String account=cfg.getString("wechatAppId");
        require(client.account().equals(account) && !account.isEmpty(),"请先保存正确的服务号 AppID");
        String ticket=WechatAuthorization.random(), digest=WechatAuthorization.hash(ticket);
        db.update("INSERT INTO auc_wechat_staff_ticket(role_key,ticket_hash,issued_by,appid,expires_at) VALUES(?,?,?,?,DATE_ADD(NOW(3),INTERVAL 10 MINUTE)) "+
                "ON DUPLICATE KEY UPDATE ticket_hash=VALUES(ticket_hash),issued_by=VALUES(issued_by),appid=VALUES(appid),expires_at=VALUES(expires_at),claimed_by=NULL",
                role,digest,admin,account);
        return Map.of("ticket",ticket,"id",digest,"ttl",600);
    }

    public String poll(String role,String id,long admin) {
        event(role);
        Map<String,Object> row=db.one("SELECT "+STATE+" state FROM auc_wechat_staff_ticket WHERE role_key=? AND ticket_hash=? AND issued_by=?",role,id,admin);
        return row==null?"expired":row.get("state").toString();
    }

    public void check(String ticket) {
        require(ticket!=null && ticket.matches("[A-Za-z0-9_-]{43}"),EXPIRED);
        Map<String,Object> row=db.one("SELECT "+STATE+" state FROM auc_wechat_staff_ticket WHERE ticket_hash=?",WechatAuthorization.hash(ticket));
        require(row!=null && !"expired".equals(row.get("state")),EXPIRED);
        require(!"used".equals(row.get("state")),USED);
    }

    @Transactional
    public String claim(String ticket,long member) {
        require(ticket!=null && ticket.matches("[A-Za-z0-9_-]{43}"),EXPIRED);
        Map<String,Object> config=config(true);
        String digest=WechatAuthorization.hash(ticket);
        Map<String,Object> row=db.one("SELECT role_key,issued_by,appid,"+STATE+" state FROM auc_wechat_staff_ticket WHERE ticket_hash=? FOR UPDATE",digest);
        require(row!=null,EXPIRED);
        require(!"used".equals(row.get("state")),USED);
        require("pending".equals(row.get("state")),EXPIRED);
        JSONObject cfg=JSONObject.parseObject(config.get("payload").toString());
        String account=cfg.getString("wechatAppId");
        require(client.account().equals(account) && account.equals(row.get("appid")),"服务号已更换，请管理员重新生成二维码");
        String role=row.get("role_key").toString();
        event(role);
        String previous=cfg.getString(role), next=Long.toString(member);
        // All assignments take the config lock first. A worker holds the previous binding until its send finishes.
        if(previous!=null && !previous.isEmpty() && !previous.equals(next)) lockBinding(account,previous);
        require(lockBinding(account,next)!=null,"请先用当前会员账号绑定微信");
        updateRecipient(role,next,"admin:"+row.get("issued_by")+"/member:"+member,config.get("revision"));
        require(db.update("UPDATE auc_wechat_staff_ticket SET claimed_by=? WHERE ticket_hash=? AND expires_at>NOW(3) AND claimed_by IS NULL",member,digest)==1,EXPIRED);
        return role;
    }

    public String subscription(long member) {
        Map<String,Object> binding=db.one("SELECT openid FROM auc_wechat_notice_binding WHERE appid=? AND user_id=?",client.account(),member);
        return binding==null?"unknown":client.subscription(binding.get("openid").toString());
    }

    @Transactional
    public void remove(String role,long revision,long admin,String expectedMember,String expectedBinding) {
        event(role);
        require(expectedMember!=null && !expectedMember.isEmpty() && expectedBinding!=null,
                "请刷新后台页面，核对接收微信后再移除");
        Map<String,Object> config=config(true);
        JSONObject cfg=JSONObject.parseObject(config.get("payload").toString());
        require(expectedMember.equals(cfg.getString(role)),"接收人已变更，请重新读取后再移除");
        Map<String,Object> binding=lockBinding(cfg.getString("wechatAppId"),expectedMember);
        require(expectedBinding.equals(binding==null?"0":binding.get("id").toString()),"接收微信已变更，请重新读取后再移除");
        updateRecipient(role,"","admin:"+admin,revision);
        db.update("UPDATE auc_wechat_staff_ticket SET ticket_hash=NULL,expires_at=NULL WHERE role_key=?",role);
    }

    private Map<String,Object> lockBinding(String account,String member) {
        return db.one("SELECT id FROM auc_wechat_notice_binding WHERE appid=? AND user_id=? FOR UPDATE",account,member);
    }

    private void updateRecipient(String role,String member,String actor,Object revision) {
        require(db.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,?,?),revision=revision+1,updated_by=? WHERE id=1 AND revision=?",
                "$."+role,member,actor,revision)==1,"配置已被其他管理员修改，请刷新后重试");
    }

    private Map<String,Object> recipient(String role) {
        String event=event(role);
        Map<String,Object> row=db.one("SELECT c.payload->>'$.wechatAppId' wechatAppId,c.payload->>'$.wechatEnabled' wechatEnabled,CAST(b.id AS CHAR) bindingRevision, "+
                "JSON_UNQUOTE(JSON_EXTRACT(c.payload,?)) memberId,JSON_UNQUOTE(JSON_EXTRACT(c.payload,?)) templateId,u.nickname,b.openid "+
                "FROM auc_feature_config c LEFT JOIN auc_user u ON u.user_id=JSON_UNQUOTE(JSON_EXTRACT(c.payload,?)) "+
                "LEFT JOIN auc_wechat_notice_binding b ON b.user_id=u.user_id AND b.appid=c.payload->>'$.wechatAppId' WHERE c.id=1",
                "$."+role,"$.templates."+event,"$."+role);
        require(row!=null,"业务配置尚未初始化");
        return row;
    }

    public Map<String,Object> status(String role) {
        Map<String,Object> r=recipient(role);
        boolean bound=r.get("openid")!=null;
        Map<String,Object> latest=bound?db.one("SELECT status,last_code,template_id,attempts FROM auc_wechat_notice_event WHERE binding_id=? AND event_type=? "+
                "AND (last_code IS NULL OR (last_code<>'READ_BATCH_COVERED' AND last_code NOT LIKE 'COVER:%')) "+
                ("officialOrderRecipient".equals(role)?" AND occurrence='official' ":"")+"ORDER BY id DESC LIMIT 1",r.get("bindingRevision"),event(role)):null;
        String following=bound && client.account().equals(r.get("wechatAppId"))?client.subscription(r.get("openid").toString()):"unknown";
        return Map.of("memberId",Objects.toString(r.get("memberId"),""),"nickname",Objects.toString(r.get("nickname"),""),
                "bindingRevision",Objects.toString(r.get("bindingRevision"),""),"bound",bound,"subscription",following,"latest",latest(latest,r));
    }

    private String latest(Map<String,Object> row,Map<String,Object> recipient) {
        if(row==null) return "暂无";
        switch(row.get("status").toString()) {
            case "accepted": return "已送达微信（服务号接口已接收）";
            case "pending": case "sending":
                String paused;
                if (!Objects.equals(row.get("template_id"),recipient.get("templateId"))) paused="原模板已停用";
                else if (!"true".equals(recipient.get("wechatEnabled")) || !client.configured(Objects.toString(recipient.get("wechatAppId"),""))) paused="业务通知已暂停";
                else return "等待发送";
                return paused+(((Number)row.get("attempts")).intValue()>0?"，请核实微信是否收到":"，该条尚未发送");
            default: return reason(Objects.toString(row.get("last_code"),""));
        }
    }

    static String reason(String code) {
        switch(code) {
            case "43004": return "该微信未关注服务号";
            case "40037": case "TEMPLATE_NOT_IN_ACCOUNT": return "模板 ID 无效或不属于此服务号";
            case "47003": case "TEMPLATE_FORMAT": case "TEMPLATE_EMPTY": case "TEMPLATE_FIELD":
            case "FIELD_VALUE": case "IDENTIFIER_LENGTH": return "模板不匹配，请检查模板字段";
            case "NO_LONGER_CURRENT": case "STALE": return "业务状态已变化，已跳过";
            case "RETRY_WINDOW": return "已超过重试时限，请检查";
            case "NETWORK_OR_RESPONSE": case "UNKNOWN_RECEIPT": return "微信接口响应异常，请稍后重试";
            default: return code.matches("-?[0-9]+")?"微信接口返回错误 "+code:"微信接口暂不可用，请稍后重试";
        }
    }

    public List<Map<String,Object>> catalog() {
        require(client.configured(client.account()),"服务器未配置服务号发送");
        List<Map<String,Object>> result=new ArrayList<>();
        try {
            for(JSONObject t:client.refreshCatalog().values()) {
                List<String> usable=new ArrayList<>();
                for(String e:CommerceFeatureConfig.EVENTS) {
                    try { fields(t,e); usable.add(e); } catch(WechatNoticeClient.Failure mismatch) { /* unavailable for this event */ }
                }
                result.add(Map.of("id",t.getString("template_id"),"title",Objects.toString(t.get("title"),""),"usable",usable));
            }
        } catch(WechatNoticeClient.Failure e) { throw new ServiceException(reason(e.code)); }
        return result;
    }

    static JSONObject fields(JSONObject definition,String event) {
        String now=LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm"));
        String number="TEST-"+System.currentTimeMillis();
        Map<String,Object> row=new HashMap<>();
        row.put("eventTime",now);
        switch(event) {
            case "orderShipped": row.put("tracking",number);row.put("carrier","测试快递");break;
            case "supportHandoff": row.put("ticketNo",number);row.put("ticketStatus","测试");row.put("visitor","测试咨询人");break;
            case "expertBookingConfirmed": row.put("visitor","测试预约人");row.put("slotTime",now);break;
            case "expertAppraisalPaid": case "liveStarted": row.put("expert","测试专家");break;
            case "customerReportReady": row.put("reportNo",number);break;
        }
        if(Arrays.asList("liveStarted","expertBookingConfirmed","customerReportReady").contains(event)) row.put("roomName","测试直播间");
        if(Arrays.asList("sellerOrderPaid","orderShipped","expertAppraisalPaid","customerReportReady").contains(event)) {
            row.put("orderNo",number);row.put("amount","0.01");
            if(!"expertAppraisalPaid".equals(event)) row.put("orderTime",now);
        }
        if(!Arrays.asList("liveStarted","expertBookingConfirmed").contains(event)) row.put("item","测试通知，无需处理");
        return WechatNoticeMessage.data(Objects.toString(definition.get("content"),""),row);
    }

    public void test(String role) {
        test(role,null);
    }

    private static void requireSameSelection(Map<String,?> expected,Map<String,Object> current) {
        for(String key:List.of("memberId","bindingRevision","wechatAppId","templateId")) {
            require(Objects.equals(expected.get(key),current.get(key)),"接收微信或模板已变更，请重新读取配置后再测试");
        }
    }

    // Reserve the cooldown in autocommit before contacting WeChat, including when the send fails.
    public void test(String role,Map<String,String> expected) {
        Map<String,Object> r=recipient(role);
        if(expected!=null) requireSameSelection(expected,r);
        require(r.get("openid")!=null,"请先扫码绑定管理员微信");
        require(client.configured(Objects.toString(r.get("wechatAppId"),"")),"服务号发送配置不可用");
        String template=Objects.toString(r.get("templateId"),"");
        require(!template.isEmpty(),"请先保存该事件的模板 ID");
        db.update("INSERT IGNORE INTO auc_wechat_staff_ticket(role_key) VALUES(?)",role);
        require(db.update("UPDATE auc_wechat_staff_ticket SET last_test_at=NOW(3) WHERE role_key=? AND "+
                "(last_test_at IS NULL OR last_test_at<=DATE_SUB(NOW(3),INTERVAL 30 SECOND))",role)==1,"请在 30 秒后再发送测试通知");
        JSONObject data;
        try {
            data=fields(client.definition(template),event(role));
        } catch(WechatNoticeClient.Failure e) { throw new ServiceException(reason(e.code)); }
        requireSameSelection(r,recipient(role));
        try {
            client.send(JSONObject.of("touser",r.get("openid"),"template_id",template,"data",data));
        } catch(WechatNoticeClient.Failure e) {
            if (Set.of("UNKNOWN_RECEIPT","NETWORK_OR_RESPONSE","INVALID_RESPONSE").contains(e.code) || e.code.startsWith("HTTP_5")) {
                throw new ServiceException("未能确认微信是否接收，请先查看服务号消息");
            }
            throw new ServiceException(reason(e.code));
        }
    }
}
