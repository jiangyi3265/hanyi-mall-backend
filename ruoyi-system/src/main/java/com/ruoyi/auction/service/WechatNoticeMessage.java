package com.ruoyi.auction.service;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.live.LiveStore;
import java.util.*;
import java.util.regex.*;

/** Resolves business data on the server. No request or template can supply a recipient or destination. */
class WechatNoticeMessage {
    private static final Pattern FIELD = Pattern.compile("^([^{}:：\\r\\n]+?)\\s*[:：]?\\s*\\{\\{([a-z_]+[0-9]+)\\.DATA}}\\s*$");
    private final LiveStore db;
    WechatNoticeMessage(LiveStore db) { this.db=db; }

    Map<String,Object> current(String event,long id,long user,String occurrence) {
        return current(event,id,user,occurrence,0);
    }

    Map<String,Object> current(String event,long id,long user,String occurrence,long eventId) {
        if ("orderShipped".equals(event) || "sellerOrderPaid".equals(event)) {
            boolean shipped="orderShipped".equals(event);
            boolean official="sellerOrderPaid".equals(event) && "official".equals(occurrence);
            String from=shipped ? " JOIN auc_shipment x ON x.order_id=o.order_id " :
                    official ? " JOIN auc_platform_shop p ON p.shop_id=1 AND p.merchant_id=o.merchant_id JOIN auc_feature_config cfg ON cfg.id=1 " :
                            " JOIN auc_merchant m ON m.merchant_id=o.merchant_id JOIN auc_order_settlement s ON s.order_id=o.order_id AND s.seller_user_id=m.user_id ";
            String recipient=shipped ? "o.user_id=? AND o.status='shipped'" :
                    (official ? "cfg.payload->>'$.officialOrderRecipient'=CAST(? AS CHAR)" :
                            "m.user_id=? AND NOT EXISTS (SELECT 1 FROM auc_platform_shop p WHERE p.shop_id=1 AND p.merchant_id=o.merchant_id)")+
                    " AND o.status IN ('pending_shipment','paid')";
            return db.one("SELECT o.order_id orderId,o.order_no orderNo,o.pay_amount amount,"+
                    "(SELECT i.title FROM auc_order_item i WHERE i.order_id=o.order_id ORDER BY i.item_id LIMIT 1) item,"+
                    (shipped?"x.carrier_name carrier,x.tracking_no tracking,":"")+
                    "DATE_FORMAT(o.created_at,'%Y年%m月%d日 %H:%i') orderTime,"+
                    "DATE_FORMAT("+ (shipped?"o.shipped_at":"o.paid_at") +",'%Y年%m月%d日 %H:%i') eventTime "+
                    "FROM auc_order o"+from+"WHERE o.order_id=? AND o.order_type IN ('normal','auction') AND "+
                    recipient,id,user);
        }
        if ("supportHandoff".equals(event)) {
            if (occurrence.startsWith("msg-")) {
                return db.one("SELECT CONCAT('CS-',t.user_id,'-',m.message_id) ticketNo, "+
                        "COALESCE(NULLIF(TRIM(u.nickname),''),CONCAT('客户',t.user_id)) visitor,'在线客服留言' item, "+
                        "'待回复' ticketStatus,DATE_FORMAT(m.created_at,'%Y年%m月%d日 %H:%i') eventTime "+
                        "FROM auc_support_thread t JOIN auc_user u ON u.user_id=t.user_id JOIN auc_feature_config cfg ON cfg.id=1 "+
                        "JOIN auc_support_message m ON m.user_id=t.user_id AND m.sender_role='user' AND m.message_id=? "+
                        "WHERE t.user_id=? AND cfg.payload->>'$.supportHandoffRecipient'=CAST(? AS CHAR) "+
                        "AND (m.message_id>t.admin_read_id OR EXISTS(SELECT 1 FROM auc_wechat_notice_event original "+
                        "JOIN auc_wechat_notice_event covered ON covered.binding_id=original.binding_id AND covered.event_type=original.event_type "+
                        "AND covered.source_id=original.source_id AND covered.last_code=CONCAT('COVER:',original.id) "+
                        "JOIN auc_support_message unread ON unread.user_id=covered.source_id AND covered.occurrence=CONCAT('msg-',unread.message_id) "+
                        "WHERE original.id=? AND original.source_id=t.user_id AND covered.status='skipped' AND unread.message_id>t.admin_read_id)) "+
                        "AND NOT EXISTS(SELECT 1 FROM auc_support_message reply WHERE reply.user_id=t.user_id AND reply.sender_role IN ('admin','ai') AND reply.message_id>m.message_id)",
                        occurrence.substring(4),id,user,eventId);
            }
            return db.one("SELECT CONCAT('CS-',t.user_id,'-',t.state_version) ticketNo,"+
                    "COALESCE(NULLIF(TRIM(u.nickname),''),CONCAT('客户',t.user_id)) visitor,'在线咨询转人工' item,"+
                    "'待接待' ticketStatus,DATE_FORMAT(t.state_changed_at,'%Y年%m月%d日 %H:%i') eventTime "+
                    "FROM auc_support_thread t JOIN auc_user u ON u.user_id=t.user_id JOIN auc_feature_config cfg ON cfg.id=1 "+
                    "WHERE t.user_id=? AND cfg.payload->>'$.supportHandoffRecipient'=CAST(? AS CHAR) AND t.state='waiting' AND CAST(t.state_version AS CHAR)=?",id,user,occurrence);
        }
        if ("expertAppraisalPaid".equals(event)) {
            return db.one("SELECT o.order_id orderId,o.order_no orderNo,o.pay_amount amount,r.id roomId,e.kind,"+
                    "JSON_UNQUOTE(JSON_EXTRACT(e.product_snapshot,'$.name')) item,u.nickname expert,"+
                    "DATE_FORMAT(e.paid_at,'%Y年%m月%d日 %H:%i') eventTime "+
                    "FROM live_entry e JOIN auc_order o ON o.order_id=e.order_id JOIN live_room r ON r.id=e.room_id "+
                    "JOIN live_income_order i ON i.entry_id=e.id JOIN auc_user u ON u.user_id=i.user_id "+
                    "WHERE e.id=? AND i.user_id=? AND o.status IN ('paid','pending_shipment') AND "+
                    "((e.kind='image' AND e.status='review_queue') OR (e.kind='paid' AND e.status='waiting' AND r.status='live' AND r.host_user_id=i.user_id))",id,user);
        }
        if ("liveStarted".equals(event)) {
            return db.one("SELECT r.id roomId,r.title roomName,u.nickname expert,DATE_FORMAT(r.started_at,'%Y年%m月%d日 %H:%i') eventTime "+
                    "FROM live_room r JOIN auc_user u ON u.user_id=r.host_user_id JOIN live_room_subscription s ON s.room_id=r.id "+
                    "WHERE r.id=? AND s.user_id=? AND s.active=1 AND r.status='live' AND CAST(r.started_at AS CHAR)=? "+
                    "AND NOT EXISTS(SELECT 1 FROM live_restriction x WHERE x.room_id IN (0,r.id) AND x.user_id=s.user_id AND x.blocked=1)",id,user,occurrence);
        }
        if ("customerReportReady".equals(event)) {
            return db.one("SELECT e.kind,r.id roomId,r.title roomName,o.order_id orderId,o.order_no orderNo,o.pay_amount amount,"+
                    "CASE e.kind WHEN 'image' THEN '图文鉴宝报告已出具' WHEN 'paid' THEN '连麦鉴宝报告已出具' WHEN 'free' THEN '连麦鉴宝报告已出具' END item,"+
                    "DATE_FORMAT(o.created_at,'%Y年%m月%d日 %H:%i') orderTime,"+
                    "JSON_UNQUOTE(JSON_EXTRACT(v.content_json,'$.reportNumber')) reportNo,DATE_FORMAT(v.published_at,'%Y年%m月%d日 %H:%i') eventTime "+
                    "FROM live_appraisal_report_version v JOIN live_entry e ON e.id=v.entry_id JOIN live_room r ON r.id=e.room_id "+
                    "LEFT JOIN auc_order o ON o.order_id=e.order_id AND o.user_id=e.user_id AND o.order_type='live_appraisal' "+
                    "WHERE e.id=? AND e.user_id=? AND v.version=1",id,user);
        }
        if ("expertBookingConfirmed".equals(event)) {
            return db.one("SELECT s.room_id roomId,r.title roomName,u.nickname visitor,DATE_FORMAT(FROM_UNIXTIME(s.start_ms/1000),'%Y年%m月%d日 %H:%i') slotTime,"+
                    "DATE_FORMAT(b.created_at,'%Y年%m月%d日 %H:%i') eventTime FROM live_expert_slot s JOIN live_room r ON r.id=s.room_id AND r.host_user_id=s.expert_id "+
                    "JOIN live_expert_booking b ON b.slot_id=s.id JOIN auc_user u ON u.user_id=b.viewer_id "+
                    "WHERE s.id=? AND s.expert_id=? AND b.viewer_id=? AND s.end_ms>UNIX_TIMESTAMP(NOW(3))*1000",id,user,occurrence);
        }
        return null;
    }

    static JSONObject data(String content,Map<String,Object> row) {
        JSONObject out=new JSONObject();
        for(String line:content.split("\\r?\\n")) {
            if(line.trim().isEmpty()) continue;
            Matcher field=FIELD.matcher(line.trim());
            if(!field.matches()) throw new WechatNoticeClient.Failure("TEMPLATE_FORMAT");
            String key=field.group(2), label=field.group(1).trim();
            Object value;
            switch(label) {
                case "订单号": case "订单编号":
                    value=row.get("orderNo");
                    // LIVE numbers may exceed the template's 32-character limit. The numeric platform
                    // order ID points to the same order. Never truncate either identifier.
                    if(value!=null && value.toString().length()>32) value=row.get("orderId");
                    break;
                case "商品名称": case "项目名称": case "服务项目": case "下单项目": value=row.get("item");break;
                case "订单金额": case "支付金额": value=row.get("amount");break;
                case "订单时间": value=row.get("orderTime");break;
                case "快递公司": case "物流公司": case "承运公司": value=row.get("carrier");break;
                case "快递号": case "快递单号": case "运单号": case "物流单号": value=row.get("tracking");break;
                case "时间": case "发货时间": case "开播时间": case "支付时间": case "发布时间": value=row.get("eventTime");break;
                case "预约时间": case "服务时间": value=row.get("slotTime");break;
                case "接单人": case "主播昵称": case "主播": case "专家": value=row.get("expert");break;
                case "直播间名称": case "直播间": case "直播主题": value=row.get("roomName");break;
                case "客人名称": case "预约人": value=row.get("visitor");break;
                case "报告编号": value=row.get("reportNo");break;
                case "工单编号": case "工单号": value=row.get("ticketNo");break;
                case "咨询类型": case "工单类型": value=row.get("item");break;
                case "咨询人": case "客户昵称": case "用户昵称": value=row.get("visitor");break;
                case "受理状态": case "工单状态": value=row.get("ticketStatus");break;
                case "提交时间": case "申请时间": case "咨询时间": value=row.get("eventTime");break;
                default: throw new WechatNoticeClient.Failure("TEMPLATE_FIELD");
            }
            if(value==null || value.toString().trim().isEmpty() || out.containsKey(key)) throw new WechatNoticeClient.Failure("FIELD_VALUE");
            String text=value.toString().trim();
            if(key.startsWith("thing") || key.startsWith("short_thing")) {
                int size=Math.min(key.startsWith("short_thing")?5:20,text.codePointCount(0,text.length()));
                text=text.substring(0,text.offsetByCodePoints(0,size));
            } else if(key.startsWith("character_string") && !text.matches("[!-~]{1,32}")) throw new WechatNoticeClient.Failure("IDENTIFIER_LENGTH");
            out.put(key,JSONObject.of("value",text));
        }
        if(out.isEmpty()) throw new WechatNoticeClient.Failure("TEMPLATE_EMPTY");
        return out;
    }

    static String page(String event,long id,Map<String,Object> row) {
        switch(event) {
            case "orderShipped": return "pages/product/order_detail?id="+id;
            case "sellerOrderPaid": return "pages/artistysj/order";
            case "expertBookingConfirmed": return "pages/live/image-appraisal?editProfile=1&roomId="+row.get("roomId");
            case "liveStarted": return "pages/live/index?id="+id;
            case "expertAppraisalPaid": return "image".equals(row.get("kind"))?"pages/live/image-appraisal?role=expert&id="+id:"pages/live/index?id="+row.get("roomId");
            case "customerReportReady": return "image".equals(row.get("kind"))?"pages/live/image-appraisal?id="+id:"pages/live/records";
            default: throw new WechatNoticeClient.Failure("EVENT_TYPE");
        }
    }
}
