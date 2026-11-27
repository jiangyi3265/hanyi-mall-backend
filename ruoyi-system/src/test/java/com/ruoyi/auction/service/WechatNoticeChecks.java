package com.ruoyi.auction.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.live.LiveStore;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Runs against a fresh loopback schema with synthetic events and simulated WeChat identities. */
public class WechatNoticeChecks {
    private static final String URL = "jdbc:mysql://127.0.0.1:33628/";
    private static final String APP = "wx0123456789abcdef";
    private static int checks;

    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        checks++;
    }
    private static void denied(Runnable work) {
        try { work.run(); } catch (RuntimeException expected) { checks++; return; }
        throw new AssertionError("Expected binding request to fail");
    }
    private static String state(Map<String,String> request) {
        return request.get("url").split("&state=")[1].split("#")[0];
    }
    private static void setup(LiveStore db) throws Exception {
        db.update("CREATE TABLE auc_feature_config(id INT PRIMARY KEY,payload JSON,revision BIGINT DEFAULT 0)");
        db.update("INSERT INTO auc_feature_config(id,payload) VALUES(1,JSON_OBJECT('wechatAppId',?,'wechatEnabled',true))", APP);
        db.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,'$.templates',JSON_OBJECT())");
        for(String event:com.ruoyi.auction.live.CommerceFeatureConfig.EVENTS)
            db.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,?,?)","$.templates."+event,"test_template_"+event);
        db.update("CREATE TABLE auc_order(order_id INT PRIMARY KEY,user_id INT,merchant_id INT,order_type VARCHAR(30),status VARCHAR(30),paid_at DATETIME,shipped_at DATETIME)");
        db.update("CREATE TABLE auc_merchant(merchant_id INT,user_id INT)");
        db.update("CREATE TABLE auc_platform_shop(shop_id INT PRIMARY KEY,merchant_id INT)");
        db.update("CREATE TABLE auc_support_thread(user_id INT PRIMARY KEY,state VARCHAR(12),state_version INT,state_changed_at DATETIME)");
        db.update("CREATE TABLE auc_order_settlement(order_id INT,seller_user_id INT)");
        db.update("CREATE TABLE live_entry(id INT PRIMARY KEY,room_id INT,order_id INT,user_id INT,kind VARCHAR(20),status VARCHAR(30),paid_at DATETIME)");
        db.update("CREATE TABLE live_income_order(order_id INT,entry_id INT,user_id INT)");
        db.update("CREATE TABLE live_room(id INT PRIMARY KEY,host_user_id INT,mode VARCHAR(24),status VARCHAR(24),started_at DATETIME(3))");
        db.update("CREATE TABLE live_room_subscription(room_id INT,user_id INT,active INT)");
        db.update("CREATE TABLE live_restriction(room_id INT,user_id INT,blocked INT)");
        db.update("CREATE TABLE live_appraisal_report_version(entry_id INT,version INT)");
        db.update("CREATE TABLE live_expert_slot(id INT,expert_id INT)");
        db.update("CREATE TABLE live_expert_booking(slot_id INT,viewer_id INT)");
        for(String name : List.of("20261120-wechat-notice.sql","20261123-operations-wechat-notice.sql")) {
            String migration = Files.readString(Path.of("deploy/database/migrations",name));
            for (int round=0; round<2; round++)
                for (String statement : migration.split(";"))
                    if (!statement.isBlank()) db.update(statement);
        }
    }
    private static WechatNoticeBinding bindings(LiveStore db) {
        WechatNoticeBinding binding = new WechatNoticeBinding(db, APP, "synthetic", true) {
            @Override String exchange(String code) { return "synthetic_" + code; }
        };
        WechatNoticeBinding disabled = new WechatNoticeBinding(db, APP, "", true);
        denied(() -> disabled.begin(1, "sessionA"));
        Map<String,String> start = binding.begin(1, "sessionA");
        String state = state(start), browser = start.get("browser");
        denied(() -> binding.callback(state, "Z".repeat(43), "a"));
        binding.callback(state, browser, "a");
        denied(() -> binding.callback(state, browser, "a"));
        denied(() -> binding.complete(2, "sessionA", state, browser));
        denied(() -> binding.complete(1, "sessionB", state, browser));
        binding.complete(1, "sessionA", state, browser);
        check(Boolean.TRUE.equals(binding.status(1).get("bound")), "account is linked");
        denied(() -> binding.complete(1, "sessionA", state, browser));
        Map<String,String> other = binding.begin(2, "sessionB");
        binding.callback(state(other), other.get("browser"), "a");
        denied(() -> binding.complete(2, "sessionB", state(other), other.get("browser")));
        check(Boolean.FALSE.equals(binding.status(2).get("bound")), "openid cannot be reassigned to another member");
        binding.unbind(2,"0");
        denied(() -> binding.complete(2, "sessionB", state(other), other.get("browser")));
        return binding;
    }
    private static void events(LiveStore db) {
        for (int id=2; id<=5; id++)
            db.update("INSERT INTO auc_wechat_notice_binding(user_id,appid,openid) VALUES(?,?,?)", id, APP, "member" + id);
        db.update("INSERT INTO auc_merchant VALUES(10,2)");
        db.update("INSERT INTO auc_order_settlement VALUES(100,2)");
        db.update("INSERT INTO auc_order VALUES(100,1,10,'normal','pending_payment',NULL,NULL)");
        db.update("UPDATE auc_order SET status='pending_shipment',paid_at=NOW() WHERE order_id=100");
        db.update("UPDATE auc_order SET status='shipped',shipped_at='2026-11-20 12:34:56' WHERE order_id=100");
        db.update("INSERT INTO live_room VALUES(20,3,'appraisal','preview',NULL)");
        db.update("INSERT INTO live_room_subscription VALUES(20,4,1),(20,1,0),(20,5,1)");
        db.update("INSERT INTO live_restriction VALUES(20,5,1)");
        db.update("UPDATE live_room SET status='live',started_at=NOW(3) WHERE id=20");
        db.update("INSERT INTO live_income_order VALUES(200,201,3)");
        db.update("INSERT INTO live_entry VALUES(201,20,200,1,'image','payment_due',NULL)");
        db.update("UPDATE live_entry SET status='review_queue',paid_at=NOW() WHERE id=201");
        db.update("INSERT INTO live_appraisal_report_version VALUES(201,1),(201,2)");
        db.update("INSERT INTO live_expert_slot VALUES(30,3)");
        db.update("INSERT INTO live_expert_booking VALUES(30,1),(30,1)");
        Map<String,Integer> expected = Map.of("sellerOrderPaid",2,"orderShipped",1,"liveStarted",4,
                "expertAppraisalPaid",3,"customerReportReady",1,"expertBookingConfirmed",3);
        List<Map<String,Object>> rows = db.list("SELECT e.event_type,b.user_id FROM auc_wechat_notice_event e JOIN auc_wechat_notice_binding b ON b.id=e.binding_id");
        check(rows.size()==6, "six distinct events");
        for (Map<String,Object> row : rows)
            check(expected.get(row.get("event_type")) == ((Number)row.get("user_id")).intValue(), "correct event recipient");
        db.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,'$.wechatEnabled',false)");
        db.update("INSERT INTO live_expert_booking VALUES(30,5)");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event")==6, "disabled events are not queued");
    }
    private static JSONObject notice(List<JSONObject> sent, String event) {
        String templateId = "test_template_" + event;
        return sent.stream().filter(message -> templateId.equals(message.getString("template_id"))).findFirst().orElseThrow();
    }
    private static void delivery(LiveStore db) {
        db.update("ALTER TABLE auc_order ADD order_no VARCHAR(40), ADD pay_amount DECIMAL(14,2), ADD created_at DATETIME DEFAULT CURRENT_TIMESTAMP");
        db.update("UPDATE auc_order SET order_no='SHOP100',pay_amount=90");
        db.update("CREATE TABLE auc_order_item(item_id INT,order_id INT,title VARCHAR(30))");
        db.update("INSERT INTO auc_order_item VALUES(1,100,'青花瓷')");
        db.update("CREATE TABLE auc_shipment(order_id INT,carrier_name VARCHAR(20),tracking_no VARCHAR(35))");
        db.update("INSERT INTO auc_shipment VALUES(100,'快递','TEST12345')");
        db.update("ALTER TABLE live_room ADD title VARCHAR(40)");
        db.update("UPDATE live_room SET title='鉴宝直播'");
        db.update("ALTER TABLE live_expert_slot ADD start_ms BIGINT,ADD end_ms BIGINT,ADD room_id INT");
        db.update("UPDATE live_expert_slot SET start_ms=UNIX_TIMESTAMP(NOW())*1000+3600000,end_ms=UNIX_TIMESTAMP(NOW())*1000+7200000,room_id=20");
        db.update("ALTER TABLE live_expert_booking ADD created_at DATETIME DEFAULT CURRENT_TIMESTAMP");
        db.update("ALTER TABLE live_appraisal_report_version ADD content_json JSON, ADD published_at DATETIME DEFAULT CURRENT_TIMESTAMP");
        db.update("UPDATE live_appraisal_report_version SET content_json=JSON_OBJECT('reportNumber','HY1')");
        db.update("ALTER TABLE live_entry ADD product_snapshot JSON");
        db.update("UPDATE live_entry SET product_snapshot=JSON_OBJECT('name','图文鉴宝')");
        db.update("CREATE TABLE auc_user(user_id INT,nickname VARCHAR(30))");
        db.update("INSERT INTO auc_user VALUES(1,'藏友'),(3,'王老师')");
        db.update("INSERT INTO auc_order(order_id,order_no,user_id,order_type,status,pay_amount,created_at) VALUES(200,REPEAT('A',36),1,'live_appraisal','pending_shipment',58.00,'2026-11-19 11:35:21')");
        String expertFields="订单号：{{character_string9.DATA}}\n下单项目：{{thing15.DATA}}\n订单金额：{{amount8.DATA}}\n接单人：{{short_thing3.DATA}}\n时间：{{time6.DATA}}";
        String shippingFields = "订单号：{{character_string1.DATA}}\n快递号：{{character_string2.DATA}}\n时间：{{time3.DATA}}\n快递公司：{{thing4.DATA}}";
        String completionFields = "订单号：{{character_string8.DATA}}\n项目名称：{{thing19.DATA}}\n订单金额：{{amount4.DATA}}\n订单时间：{{time9.DATA}}";
        String reportFields = "报告编号：{{character_string1.DATA}}\n发布时间：{{time2.DATA}}";
        Map<String,String> templates = Map.of(
                "test_template_expertAppraisalPaid", expertFields,
                "test_template_orderShipped", shippingFields,
                "test_template_expertBookingConfirmed", "客人名称：{{thing6.DATA}}\n服务时间：{{time8.DATA}}",
                "test_template_sellerOrderPaid", "订单号：{{character_string9.DATA}}\n下单项目：{{thing15.DATA}}\n订单金额：{{amount8.DATA}}\n时间：{{time6.DATA}}",
                "test_template_liveStarted", "直播间名称：{{thing1.DATA}}\n开播时间：{{time2.DATA}}",
                "test_template_customerReportReady", completionFields);
        List<JSONObject> sent=new ArrayList<>();
        WechatNoticeClient client=new WechatNoticeClient(APP,"synthetic",true) {
            @Override JSONObject definition(String id) {
                if (!templates.containsKey(id)) throw new AssertionError("Unexpected template " + id);
                return JSONObject.of("content",templates.get(id));
            }
            @Override String send(JSONObject body) { sent.add(body); return "received-"+sent.size(); }
        };
        WechatNoticeDelivery sender=new WechatNoticeDelivery(db,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.jdbc.getDataSource()),client);
        sender.dispatch();
        check(sent.isEmpty(),"disabled dispatch");
        db.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,'$.wechatEnabled',true)");
        sender.dispatch();
        sender.dispatch();
        check(sent.size()==5,"send only relevant events once");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE status='accepted'")==5,"provider receipts saved");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE status='skipped' AND event_type='sellerOrderPaid'")==1,"skip seller reminder for shipped order");
        JSONObject expert=notice(sent,"expertAppraisalPaid");
        check("member3".equals(expert.getString("touser")) && "王老师".equals(expert.getJSONObject("data").getJSONObject("short_thing3").getString("value")),"expert template and recipient");
        check("200".equals(expert.getJSONObject("data").getJSONObject("character_string9").getString("value")),"long identifier uses actual numeric ID");
        JSONObject shipment = notice(sent,"orderShipped");
        check("synthetic_a".equals(shipment.getString("touser")), "shipment goes to the bound buyer");
        check("https://www.hanyipaimai.com/#/pages/product/order_detail?id=100".equals(shipment.getString("url")), "shipment links to its order");
        JSONObject shippingData = JSONObject.of(
                "character_string1", JSONObject.of("value", "SHOP100"),
                "character_string2", JSONObject.of("value", "TEST12345"),
                "time3", JSONObject.of("value", "2026年11月20日 12:34"),
                "thing4", JSONObject.of("value", "快递"));
        check(shippingData.equals(shipment.getJSONObject("data")), "all four fields match shipping template 52122");
        JSONObject booking=notice(sent,"expertBookingConfirmed");
        String slotTime=(String)db.one("SELECT DATE_FORMAT(FROM_UNIXTIME(start_ms/1000),'%Y年%m月%d日 %H:%i') slot_time FROM live_expert_slot WHERE id=30").get("slot_time");
        check("member3".equals(booking.getString("touser")) && booking.getString("url").endsWith("/pages/live/image-appraisal?editProfile=1&roomId=20"), "booking reaches the expert and links to the correct room's roster");
        check(JSONObject.of("thing6",JSONObject.of("value","藏友"),"time8",JSONObject.of("value",slotTime)).equals(booking.getJSONObject("data")), "booking card contains the visitor and the reserved time");
        JSONObject live=notice(sent,"liveStarted");
        check("member4".equals(live.getString("touser")) && live.getString("url").endsWith("/pages/live/index?id=20")
                && "鉴宝直播".equals(live.getJSONObject("data").getJSONObject("thing1").getString("value")),
                "subscribed viewer gets their live room");
        JSONObject report=notice(sent,"customerReportReady");
        check("synthetic_a".equals(report.getString("touser")) && report.getString("url").endsWith("/pages/live/image-appraisal?id=201"),
                "report owner gets their private detail link");
        check(JSONObject.of("character_string8",JSONObject.of("value","200"),"thing19",JSONObject.of("value","图文鉴宝报告已出具"),
                "amount4",JSONObject.of("value","58.00"),"time9",JSONObject.of("value","2026年11月19日 11:35")).equals(report.getJSONObject("data")),
                "order-completion report card uses actual order ID, amount and creation time");
        denied(()->WechatNoticeMessage.data("未知字段：{{thing1.DATA}}",Collections.emptyMap()));
        db.update("UPDATE auc_wechat_notice_event SET status='sending',due_at=NOW(),first_attempt=DATE_SUB(NOW(),INTERVAL 11 MINUTE) WHERE event_type='orderShipped'");
        sender.dispatch();
        check(sent.size()==5 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE status='review' AND last_code='RETRY_WINDOW'")==1,"no resend after provider deduplication window");
        db.update("INSERT INTO auc_order(order_id,user_id,merchant_id,order_type,status,order_no,pay_amount) VALUES(101,1,10,'normal','pending_payment','SHOP101',150)");
        db.update("INSERT INTO auc_order_item VALUES(2,101,'岩茶')");
        db.update("INSERT INTO auc_order_settlement VALUES(101,2)");
        db.update("UPDATE auc_order SET status='pending_shipment',paid_at='2026-11-20 13:34:56' WHERE order_id=101");
        sender.dispatch();
        sender.dispatch();
        check(sent.size()==6,"paid order triggers exactly one seller message");
        JSONObject seller=notice(sent,"sellerOrderPaid");
        check("member2".equals(seller.getString("touser")) && seller.getString("url").endsWith("/pages/artistysj/order"),"paid order goes to the shop owner");
        check(JSONObject.of("character_string9",JSONObject.of("value","SHOP101"),"thing15",JSONObject.of("value","岩茶"),
                "amount8",JSONObject.of("value","150.00"),"time6",JSONObject.of("value","2026年11月20日 13:34")).equals(seller.getJSONObject("data")),"seller card shows the paid order and amount");
        db.update("INSERT INTO auc_order(order_id,order_no,user_id,order_type,status,pay_amount,created_at) VALUES(300,'LIVE300',1,'live_appraisal','completed',68,'2026-11-20 11:06:07')");
        db.update("INSERT INTO live_entry(id,room_id,order_id,user_id,kind,status) VALUES(301,20,300,1,'paid','completed'),(302,20,NULL,1,'free','completed')");
        db.update("INSERT INTO live_appraisal_report_version(entry_id,version,content_json,published_at) VALUES(301,1,JSON_OBJECT('reportNumber','HY301'),'2026-11-21 12:34:00'),(302,1,JSON_OBJECT('reportNumber','HY302'),'2026-11-21 13:12:00')");
        sender.dispatch();
        check(sent.size()==7,"only the paid live appraisal can produce an order-completion card");
        JSONObject paidReport=sent.get(6);
        check("synthetic_a".equals(paidReport.getString("touser")) && paidReport.getString("url").endsWith("/pages/live/records") &&
                JSONObject.of("character_string8",JSONObject.of("value","LIVE300"),"thing19",JSONObject.of("value","连麦鉴宝报告已出具"),
                    "amount4",JSONObject.of("value","68.00"),"time9",JSONObject.of("value","2026年11月20日 11:06")).equals(paidReport.getJSONObject("data")),
                "paid co-host report card goes to its owner with the original order number");
        WechatNoticeMessage messages = new WechatNoticeMessage(db);
        check(messages.current("customerReportReady",301,3,"")==null,"another member cannot receive the order or report");
        Map<String,Object> freeReport=messages.current("customerReportReady",302,1,"");
        check(JSONObject.of("character_string1",JSONObject.of("value","HY302"),"time2",JSONObject.of("value","2026年11月21日 13:12"))
                .equals(WechatNoticeMessage.data(reportFields,freeReport)),"a report-only template still works for a free appraisal");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='customerReportReady' AND source_id=302 AND status='review' AND last_code='FIELD_VALUE'")==1,
                "free appraisal cannot send fictitious order details");
    }
    private static void operations(LiveStore db) {
        db.update("INSERT INTO auc_platform_shop VALUES(1,12)");
        db.update("INSERT INTO auc_merchant VALUES(12,99)");
        db.update("INSERT INTO auc_wechat_notice_binding(user_id,appid,openid) VALUES(99,?,'official_merchant_owner')", APP);
        db.update("INSERT INTO auc_support_thread VALUES(1,'ai',0,NOW())");
        db.update("UPDATE auc_support_thread SET state='waiting',state_version=1 WHERE user_id=1");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='supportHandoff'")==0,"no default staff recipient");
        db.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,'$.officialOrderRecipient','4','$.supportHandoffRecipient','5')");
        db.update("UPDATE auc_support_thread SET state='ai',state_version=2 WHERE user_id=1");
        db.update("UPDATE auc_support_thread SET state='waiting',state_version=3 WHERE user_id=1");
        db.update("UPDATE auc_support_thread SET state='human',state_version=4 WHERE user_id=1");
        db.update("UPDATE auc_support_thread SET state='ai',state_version=5 WHERE user_id=1");
        db.update("UPDATE auc_support_thread SET state='waiting',state_version=6 WHERE user_id=1");
        db.update("UPDATE auc_support_thread SET state='waiting' WHERE user_id=1");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='supportHandoff'")==2,"one event per transition into the waiting queue");
        db.update("INSERT INTO auc_order(order_id,order_no,user_id,merchant_id,order_type,status,pay_amount) VALUES(105,'OFFICIAL105',1,12,'normal','pending_payment',8.80)");
        db.update("INSERT INTO auc_order_settlement VALUES(105,99)");
        db.update("INSERT INTO auc_order_item VALUES(3,105,'官方茶杯')");
        db.update("UPDATE auc_order SET status='pending_shipment',paid_at=NOW() WHERE order_id=105");
        db.update("UPDATE auc_order SET status='pending_shipment' WHERE order_id=105");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='sellerOrderPaid' AND source_id=105")==1,"official order enqueues only official staff event without merchant duplicate");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='sellerOrderPaid' AND occurrence='official'")==1,"one official-store event");
        WechatNoticeMessage resolver=new WechatNoticeMessage(db);
        check(resolver.current("sellerOrderPaid",101,4,"official")==null,"staff do not receive another shop's order");
        check(resolver.current("sellerOrderPaid",105,99,"")==null,"official order never resolves through normal merchant path");
        check(resolver.current("sellerOrderPaid",105,2,"official")==null && resolver.current("supportHandoff",1,2,"6")==null,"recheck assigned recipients at delivery");
        // Blank customer nickname falls back cleanly instead of failing FIELD_VALUE.
        db.update("INSERT INTO auc_user VALUES(6,'   ')");
        db.update("INSERT INTO auc_support_thread VALUES(6,'ai',0,NOW())");
        db.update("UPDATE auc_support_thread SET state='waiting',state_version=1 WHERE user_id=6");
        Map<String,Object> blankNick=resolver.current("supportHandoff",6,5,"1");
        check(blankNick!=null && "客户6".equals(blankNick.get("visitor")),"blank nickname falls back to member label");
        db.update("UPDATE auc_support_thread SET state='human',state_version=2 WHERE user_id=6");
        List<JSONObject> sent=new ArrayList<>();
        int[] sendAttempts = {0};
        WechatNoticeClient client=new WechatNoticeClient(APP,"synthetic",true) {
            @Override JSONObject definition(String id) {
                if (id.endsWith("supportHandoff")) return JSONObject.of("content","咨询类型：{{thing1.DATA}}\n咨询人：{{thing4.DATA}}\n咨询时间：{{time2.DATA}}\n工单状态：{{thing3.DATA}}");
                if (id.endsWith("orderShipped")) return JSONObject.of("content","订单号：{{character_string1.DATA}}\n快递号：{{character_string2.DATA}}\n时间：{{time3.DATA}}\n快递公司：{{thing4.DATA}}");
                return JSONObject.of("content","订单号：{{character_string1.DATA}}\n订单时间：{{time2.DATA}}");
            }
            @Override String send(JSONObject body) {
                sendAttempts[0]++;
                if (sendAttempts[0]==1) throw new WechatNoticeClient.Failure("NETWORK_OR_RESPONSE");
                sent.add(body); return "mock-staff-"+sent.size();
            }
        };
        WechatNoticeDelivery worker=new WechatNoticeDelivery(db,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.jdbc.getDataSource()),client);
        worker.dispatch();
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE status='pending' AND last_code='NETWORK_OR_RESPONSE'")==1,"retryable failure reschedules pending");
        db.update("UPDATE auc_wechat_notice_event SET due_at=NOW(3) WHERE status='pending'");
        worker.dispatch();worker.dispatch();
        check(sent.size()==2,"only the open handoff and official order delivered, once each after transient retry");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='supportHandoff' AND source_id=6 AND status='skipped' AND last_code='NO_LONGER_CURRENT'")==1,"taken-over handoff is skipped");
        JSONObject support=notice(sent,"supportHandoff"), official=notice(sent,"sellerOrderPaid");
        check("member5".equals(support.getString("touser")) && support.getString("url").endsWith("/admin/auction/support"),"handoff opens the staff inbox");
        check("待接待".equals(support.getJSONObject("data").getJSONObject("thing3").getString("value")),"support status matches waiting queue");
        check("member4".equals(official.getString("touser")) && official.getString("url").endsWith("/admin/auction/platform-shop"),"official order opens shop administration");
        check("OFFICIAL105".equals(official.getJSONObject("data").getJSONObject("character_string1").getString("value")),"official order has its own number");
        check(official.getJSONObject("data").getJSONObject("time2").getString("value").matches("\\d{4}年\\d{2}月\\d{2}日 \\d{2}:\\d{2}"),"official order supports orderTime template field");
        // Official shop shipment notifies bound buyer once; unsubscribed buyer (43004) is skipped cleanly.
        db.update("INSERT INTO auc_wechat_notice_binding(user_id,appid,openid) VALUES(1,?,'buyer_rebound')", APP);
        db.update("INSERT INTO auc_shipment VALUES(105,'顺丰速运','SFOFFICIAL105')");
        db.update("UPDATE auc_order SET status='shipped',shipped_at='2026-11-23 15:00:00' WHERE order_id=105");
        db.update("UPDATE auc_order SET status='shipped' WHERE order_id=105");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='orderShipped' AND source_id=105")==1,"official order shipment enqueues once");
        worker.dispatch();worker.dispatch();
        check(sent.size()==3,"official order shipment delivered once");
        JSONObject officialShip=notice(sent,"orderShipped");
        check("buyer_rebound".equals(officialShip.getString("touser")) && officialShip.getString("url").endsWith("/#/pages/product/order_detail?id=105"),"official shipment goes to buyer order detail");
        // Unsubscribed recipient (43004) marks skipped without retry.
        db.update("INSERT INTO auc_order(order_id,order_no,user_id,merchant_id,order_type,status,pay_amount) VALUES(106,'OFFICIAL106',1,12,'normal','pending_shipment',19.00)");
        db.update("INSERT INTO auc_order_item VALUES(4,106,'官方笔洗')");
        db.update("INSERT INTO auc_shipment VALUES(106,'中通','ZTO106')");
        db.update("UPDATE auc_order SET status='shipped',shipped_at='2026-11-23 16:00:00' WHERE order_id=106");
        WechatNoticeClient unsubscribed=new WechatNoticeClient(APP,"synthetic",true) {
            @Override JSONObject definition(String id) { return JSONObject.of("content","订单号：{{character_string1.DATA}}"); }
            @Override String send(JSONObject body) { throw new WechatNoticeClient.Failure("43004"); }
        };
        new WechatNoticeDelivery(db,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.jdbc.getDataSource()),unsubscribed).dispatch();
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='orderShipped' AND source_id=106 AND status='skipped' AND last_code='43004'")==1,"unsubscribed buyer marked skipped");
        // Template catalog refreshes on cache miss after cooldown so newly configured templates are found.
        int[] fetches={0};
        // Fully manual consultations share the staff template, including when there is no AI state transition.
        db.update("ALTER TABLE auc_support_thread ADD admin_read_id BIGINT NOT NULL DEFAULT 0");
        db.update("CREATE TABLE auc_support_message(message_id BIGINT PRIMARY KEY,user_id BIGINT,sender_role VARCHAR(12),created_at DATETIME DEFAULT CURRENT_TIMESTAMP,KEY(user_id,message_id))");
        WechatStaffNotices staff=new WechatStaffNotices(db,client);
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(10,6,'user'),(11,6,'ai'),(12,6,'user')");
        staff.queueUnreadInquiry(6);
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(13,6,'user')");
        staff.queueUnreadInquiry(6);
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-12'")==1,"consecutive messages after AI reply enqueue only the first new inquiry");
        check(resolver.current("supportHandoff",6,4,"msg-12")==null,"only configured support staff can receive a manual inquiry");
        int before=sent.size();
        worker.dispatch();worker.dispatch();
        check(sent.size()==before+1 && "member5".equals(sent.get(before).getString("touser")),"manual consultation goes once to the on-duty staff member");
        check("待回复".equals(sent.get(before).getJSONObject("data").getJSONObject("thing3").getString("value")),"manual inquiry has a waiting-for-reply status");
        db.update("UPDATE auc_support_thread SET admin_read_id=13 WHERE user_id=6");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(14,6,'user')");
        staff.queueUnreadInquiry(6);
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(15,6,'admin')");
        worker.dispatch();
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-14' AND last_code='NO_LONGER_CURRENT'")==1,"already answered inquiry skipped");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(16,6,'user')");
        staff.queueUnreadInquiry(6);
        db.update("UPDATE auc_support_thread SET admin_read_id=16 WHERE user_id=6");
        worker.dispatch();
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-16' AND last_code='NO_LONGER_CURRENT'")==1,"already read inquiry skipped");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(17,6,'user'),(18,6,'user')");
        staff.queueUnreadInquiry(6);
        long partialId=db.count("SELECT id FROM auc_wechat_notice_event WHERE occurrence='msg-17'");
        db.update("UPDATE auc_support_thread SET admin_read_id=17 WHERE user_id=6");
        staff.advanceUnreadInquiry(6,16,17);
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(19,6,'user')");
        staff.queueUnreadInquiry(6);
        before=sent.size();
        worker.dispatch();
        check(sent.size()==before+1 && db.count("SELECT id FROM auc_wechat_notice_event WHERE occurrence='msg-18' AND status='accepted'")==partialId,
                "a partially read batch keeps one delivery identity for its remaining unread messages");
        staff.advanceUnreadInquiry(6,17,18);
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-19' AND attempts=0 AND status='skipped' AND last_code='READ_BATCH_COVERED'")==1,
                "reading part of an accepted batch does not send a second notice");
        db.update("UPDATE auc_support_thread SET state='waiting',state_version=3 WHERE user_id=6");
        worker.dispatch();
        check(sent.size()==before+2,"customer requesting a person after an accepted inquiry produces a new handoff notice");
        db.update("UPDATE auc_support_thread SET state='ai',state_version=4,admin_read_id=19 WHERE user_id=6");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(20,6,'user')");
        staff.queueUnreadInquiry(6);
        db.update("UPDATE auc_support_thread SET state='waiting',state_version=5 WHERE user_id=6");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(21,6,'user')");
        staff.queueWaitingInquiry(6,21);
        before=sent.size();
        worker.dispatch();worker.dispatch();
        check(sent.size()==before+1 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-20' AND last_code='NO_LONGER_CURRENT'")==1 &&
                db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE event_type='supportHandoff' AND source_id=6 AND occurrence='5' AND status='accepted'")==1,
                "an actionable handoff supersedes the same recipient's still-pending manual alert");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(22,6,'user')");
        staff.queueWaitingInquiry(6,22);
        worker.dispatch();
        check(sent.size()==before+1,"follow-up during the same unread handoff batch does not alert twice");
        db.update("UPDATE auc_support_thread SET admin_read_id=22 WHERE user_id=6");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(23,6,'user')");
        staff.queueWaitingInquiry(6,23);
        worker.dispatch();
        check(sent.size()==before+2 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-23' AND status='accepted'")==1,
                "a fresh unread batch after the agent read the handoff can notify while the case is still waiting");
        db.update("UPDATE auc_support_thread SET state='human',state_version=6,admin_read_id=23 WHERE user_id=6");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(24,6,'user'),(25,6,'user')");
        staff.queueUnreadInquiry(6);
        db.update("UPDATE auc_support_thread SET admin_read_id=24 WHERE user_id=6");
        staff.queueUnreadInquiry(6); // Legacy data can already have the new anchor.
        staff.advanceUnreadInquiry(6,23,24);
        before=sent.size();
        worker.dispatch();
        check(sent.size()==before+1 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-25' AND status='accepted'")==1,
                "a pre-existing event at the remaining unread anchor does not abort marking a page as read");
        WechatNoticeClient refreshing=new WechatNoticeClient(APP,"synthetic",true) {
            @Override Map<String,JSONObject> fetchCatalog() {
                fetches[0]++;
                if (fetches[0]==1) return Map.of("old_tmpl",JSONObject.of("template_id","old_tmpl","content","订单号：{{character_string1.DATA}}"));
                return Map.of("old_tmpl",JSONObject.of("template_id","old_tmpl","content","订单号：{{character_string1.DATA}}"),
                        "new_tmpl",JSONObject.of("template_id","new_tmpl","content","工单状态：{{thing3.DATA}}"));
            }
        };
        check(refreshing.definition("old_tmpl")!=null && fetches[0]==1,"initial catalog fetch caches templates");
        try {
            java.lang.reflect.Field fetchedAt=WechatNoticeClient.class.getDeclaredField("catalogFetchedAt");
            fetchedAt.setAccessible(true);fetchedAt.setLong(refreshing,System.currentTimeMillis()-6000);
        } catch (Exception ex) { throw new AssertionError(ex); }
        check("工单状态：{{thing3.DATA}}".equals(refreshing.definition("new_tmpl").getString("content")) && fetches[0]==2,"catalog miss refreshes new template");
        String schemaSql;
        try { schemaSql=Files.readString(Path.of("deploy/database/schema.sql")); } catch (Exception ex) { throw new AssertionError(ex); }
        check(schemaSql.contains("ix_notice_dispatch") && schemaSql.contains("template_id VARCHAR(128)"),"schema.sql auc_wechat_notice_event matches delivery migration");
    }
    private static void staffConfiguration(LiveStore db) throws Exception {
        db.update("ALTER TABLE auc_feature_config ADD updated_by VARCHAR(30)");
        db.update("CREATE TABLE auc_app_config(config_key VARCHAR(80),config_value TEXT)");
        com.ruoyi.auction.live.CommerceFeatureConfig service=new com.ruoyi.auction.live.CommerceFeatureConfig();
        java.lang.reflect.Field store=service.getClass().getDeclaredField("db");
        store.setAccessible(true);store.set(service,db);
        org.springframework.transaction.support.TransactionTemplate tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.jdbc.getDataSource()));
        String ddl=Files.readString(Path.of("deploy/database/migrations/20261124-staff-notice.sql"));
        for(int i=0;i<2;i++) tx.executeWithoutResult(s->{for(String sql:ddl.split(";")) if(!sql.isBlank()) db.jdbc.execute(sql);});
        String official="officialOrderRecipient",support="supportHandoffRecipient";
        String template="test_template_sellerOrderPaid";
        List<JSONObject> sent=new ArrayList<>();
        WechatNoticeClient client=new WechatNoticeClient(APP,"synthetic",true) {
            @Override Map<String,JSONObject> fetchCatalog() {
                return Map.of(template,JSONObject.of("template_id",template,"title","订单","content","订单号：{{character_string1.DATA}}\n商品名称：{{thing2.DATA}}"));
            }
            @Override String send(JSONObject data) { sent.add(data); return "mock"; }
            @Override String subscription(String openid) {return "unfollowed";}
        };
        WechatStaffNotices staff=new WechatStaffNotices(db,client);
        Map<String,Object> settings=service.read();
        Map<String,Object> qr=tx.execute(s->staff.issue(official,10));
        String ticket=qr.get("ticket").toString(),id=qr.get("id").toString();
        check(ticket.length()==43 && !ticket.equals(id) && "pending".equals(staff.poll(official,id,10)),"hashed, pending ticket");
        check("expired".equals(staff.poll(official,id,11)),"different issuer cannot poll");
        denied(()->tx.execute(s->staff.claim(ticket,555)));
        db.update("UPDATE auc_wechat_staff_ticket SET expires_at=NOW() WHERE role_key=?",official);
        denied(()->tx.execute(s->staff.claim(ticket,3)));
        Map<String,Object> fresh=tx.execute(s->staff.issue(official,11));
        String valid=fresh.get("ticket").toString();
        denied(()->staff.check(ticket));
        staff.check(valid);
        check(official.equals(tx.execute(s->staff.claim(valid,3))),"role claimed");
        denied(()->tx.execute(s->staff.claim(valid,4)));
        check("used".equals(staff.poll(official,fresh.get("id").toString(),11)),"issuer sees used");
        Map<String,Object> stored=service.read();
        check("3".equals(stored.get(official)) && "5".equals(stored.get(support)) && ((Number)stored.get("revision")).intValue()==1,"only role modified");
        check(db.count("SELECT COUNT(*) FROM auc_feature_config WHERE updated_by='admin:11/member:3'")==1,"claim audit");
        denied(()->service.save(settings,"test"));
        stored.put(official,"");stored.put(support,"999");
        ((Map<?,?>)stored.get("templates")).remove("supportHandoff");
        Map<String,Object> next=tx.execute(s->service.save(stored,"test"));
        check("3".equals(next.get(official)) && "5".equals(next.get(support)),"ordinary save preserves QR recipients");
        check("test_template_supportHandoff".equals(((Map<?,?>)next.get("templates")).get("supportHandoff")),"older admin preserves the handoff template");
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id,status,last_code) "+
                "SELECT id,'sellerOrderPaid',9001,'official',?,'review','43004' FROM auc_wechat_notice_binding WHERE appid=? AND user_id=3",template,APP);
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id,status) "+
                "SELECT id,'sellerOrderPaid',9002,'official',?,'accepted' FROM auc_wechat_notice_binding WHERE appid=? AND user_id=4",template,APP);
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id,status) "+
                "SELECT id,'sellerOrderPaid',9003,'',?,'accepted' FROM auc_wechat_notice_binding WHERE appid=? AND user_id=3",template,APP);
        Map<String,Object> status=staff.status(official);
        check(Boolean.TRUE.equals(status.get("bound")) && !status.containsKey("openid") && "unfollowed".equals(status.get("subscription")),"private role status");
        check("该微信未关注服务号".equals(status.get("latest")),"official card ignores another recipient and ordinary merchant orders");
        db.update("INSERT INTO auc_user VALUES(5,'当前值班测试')");
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id,status) "+
                "SELECT id,'supportHandoff',9004,'msg-9004','test_template_supportHandoff','accepted' FROM auc_wechat_notice_binding WHERE appid=? AND user_id=5",APP);
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id,status,last_code) "+
                "SELECT id,'supportHandoff',9005,'msg-9005','test_template_supportHandoff','review','43004' FROM auc_wechat_notice_binding WHERE appid=? AND user_id=4",APP);
        check(staff.status(support).get("latest").toString().contains("服务号接口已接收"),"support card only reports its own recipient's latest delivery");
        Map<String,String> selection=Map.of("memberId","3","bindingRevision",status.get("bindingRevision").toString(),"wechatAppId",APP,"templateId",template);
        for(String key:selection.keySet()) {
            Map<String,String> stale=new HashMap<>(selection);
            stale.put(key,"old-value");
            denied(()->staff.test(official,stale));
        }
        check(sent.isEmpty() && db.count("SELECT COUNT(*) FROM auc_wechat_staff_ticket WHERE last_test_at IS NOT NULL")==0,
                "stale role, binding, account or template sends nothing and preserves cooldown");
        List<?> usable=(List<?>)staff.catalog().get(0).get("usable");
        check(usable.contains("sellerOrderPaid") && !usable.contains("supportHandoff"),"event-specific compatibility");
        long count=db.count("SELECT COUNT(*) FROM auc_wechat_notice_event");
        staff.test(official,selection);denied(()->staff.test(official));
        JSONObject fields=sent.get(0).getJSONObject("data");
        check(sent.size()==1 && fields.getJSONObject("character_string1").getString("value").startsWith("TEST-") &&
                "测试通知，无需处理".equals(fields.getJSONObject("thing2").getString("value")) && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event")==count,"synthetic immediate send and cooldown");
        for(String code:List.of("43004","40037","47003","NETWORK_OR_RESPONSE","UNKNOWN_RECEIPT")) {
            db.update("UPDATE auc_wechat_staff_ticket SET last_test_at=NULL WHERE role_key=?",official);
            WechatNoticeClient failing=new WechatNoticeClient(APP,"synthetic",true) {
                @Override JSONObject definition(String id){return client.definition(id);}
                @Override String send(JSONObject msg){throw new Failure(code);}
            };
            try { new WechatStaffNotices(db,failing).test(official);throw new AssertionError("expected provider failure"); }
            catch(com.ruoyi.common.exception.ServiceException expected) {
                String message=List.of("NETWORK_OR_RESPONSE","UNKNOWN_RECEIPT").contains(code)?
                        "未能确认微信是否接收，请先查看服务号消息":WechatStaffNotices.reason(code);
                check(message.equals(expected.getMessage()),"mapped send outcome "+code);
            }
        }
        db.update("UPDATE auc_wechat_staff_ticket SET last_test_at=NULL WHERE role_key=?",official);
        WechatNoticeClient offlineCatalog=new WechatNoticeClient(APP,"synthetic",true) {
            @Override JSONObject definition(String id) {throw new Failure("NETWORK_OR_RESPONSE");}
            @Override String send(JSONObject msg) {throw new AssertionError("must not send when catalog lookup fails");}
        };
        try {new WechatStaffNotices(db,offlineCatalog).test(official);throw new AssertionError("expected catalog failure");}
        catch(com.ruoyi.common.exception.ServiceException expected) {
            check(WechatStaffNotices.reason("NETWORK_OR_RESPONSE").equals(expected.getMessage()),"catalog failure is distinct from uncertain send");
        }
        long roleRevision=((Number)next.get("revision")).longValue();
        String supportBinding=staff.status(support).get("bindingRevision").toString();
        denied(()->tx.executeWithoutResult(s->staff.remove(support,0,11,"5",supportBinding)));
        denied(()->tx.executeWithoutResult(s->staff.remove(support,roleRevision,11,null,null)));
        denied(()->tx.executeWithoutResult(s->staff.remove(support,roleRevision,11,"4",supportBinding)));
        tx.executeWithoutResult(s->{
            db.update("DELETE FROM auc_wechat_notice_binding WHERE appid=? AND user_id=5",APP);
            staff.remove(support,roleRevision,11,"5","0");
            check("".equals(service.read().get(support)),"an explicitly confirmed unbound recipient can be removed");
            s.setRollbackOnly();
        });
        tx.executeWithoutResult(s->staff.remove(support,roleRevision,11,"5",supportBinding));
        check("".equals(service.read().get(support)) && "3".equals(service.read().get(official)),"revision-safe removal");
        check("暂无".equals(staff.status(support).get("latest")),"removed support recipient has no delivery history");

        // Re-enabling wechatEnabled must re-verify that configured staff recipients are still bound.
        java.lang.reflect.Field clientField=service.getClass().getDeclaredField("noticeClient");
        clientField.setAccessible(true);
        clientField.set(service,new WechatNoticeClient(APP,"synthetic",true));
        db.update("DELETE FROM auc_wechat_notice_binding WHERE user_id=3 AND appid=?",APP);
        Map<String,Object> enabling=service.read();
        enabling.put("wechatEnabled",true);
        denied(()->service.save(enabling,"test"));
        db.update("INSERT INTO auc_wechat_notice_binding(user_id,appid,openid) VALUES(3,?,'member3_rebound')",APP);
        check("暂无".equals(staff.status(official).get("latest")),"new WeChat binding does not inherit old history");
        db.update("UPDATE auc_wechat_staff_ticket SET last_test_at=NULL WHERE role_key=?",official);
        denied(()->staff.test(official,selection));
        check(sent.size()==1,"old card cannot send to the same member's replacement WeChat");
        long unchangedRevision=((Number)enabling.get("revision")).longValue();
        denied(()->tx.executeWithoutResult(s->staff.remove(official,unchangedRevision,11,"3",selection.get("bindingRevision"))));
        check("3".equals(service.read().get(official)) && ((Number)service.read().get("revision")).longValue()==unchangedRevision,
                "a stale card cannot remove the same member's replacement WeChat or advance the config revision");
        check(Boolean.TRUE.equals(service.save(enabling,"test").get("wechatEnabled")),"rebound staff recipient allows enabling wechat notifications");
        WechatNoticeClient slowCatalog=new WechatNoticeClient(APP,"synthetic",true) {
            @Override JSONObject definition(String id) {
                db.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,'$.officialOrderRecipient','4'),revision=revision+1");
                return client.definition(id);
            }
            @Override String send(JSONObject data) { throw new AssertionError("must not send after replacement during catalog fetch"); }
        };
        denied(()->new WechatStaffNotices(db,slowCatalog).test(official));
        supportTemplateRotation(db,service,tx);
        changeDutyDuringDelivery(db,tx);
    }

    private static void changeDutyDuringDelivery(LiveStore db,org.springframework.transaction.support.TransactionTemplate tx) {
        String support="supportHandoffRecipient",official="officialOrderRecipient";
        CountDownLatch readingTemplate=new CountDownLatch(1),resumeSend=new CountDownLatch(1);
        List<String> recipients=new ArrayList<>();
        WechatNoticeClient client=new WechatNoticeClient(APP,"fixture",true) {
            @Override JSONObject definition(String id) {
                readingTemplate.countDown();awaitSignal(resumeSend);
                return JSONObject.of("content","工单编号：{{character_string1.DATA}}");
            }
            @Override String send(JSONObject msg) {recipients.add(msg.getString("touser"));return "receipt"+recipients.size();}
            @Override String subscription(String openid) {return "following";}
        };
        WechatStaffNotices staff=new WechatStaffNotices(db,client);
        WechatNoticeDelivery worker=new WechatNoticeDelivery(db,tx.getTransactionManager(),client);
        String supportTicket=tx.execute(s->staff.issue(support,11)).get("ticket").toString();
        String officialTicket=tx.execute(s->staff.issue(official,12)).get("ticket").toString();
        for(int uid:List.of(901,902,903)) {
            db.update("INSERT INTO auc_user VALUES(?,'访客')",uid);
            db.update("INSERT INTO auc_support_thread VALUES(?,'ai',0,NOW(),0)",uid);
            db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(?,?,'user')",3000+uid,uid);
        }
        staff.queueUnreadInquiry(901);staff.queueUnreadInquiry(902);
        db.update("UPDATE auc_wechat_notice_event SET due_at=NOW(3)+INTERVAL 1 HOUR WHERE source_id=902");
        CompletableFuture<Void> delivery=CompletableFuture.runAsync(worker::dispatch);
        try {
            awaitSignal(readingTemplate);
            try {
                tx.executeWithoutResult(s->{
                    db.jdbc.execute("SET SESSION innodb_lock_wait_timeout=1");
                    staff.claim(supportTicket,4);
                });
                throw new AssertionError("the duty change finished while the original WeChat delivery was still preparing");
            } catch(org.springframework.dao.DataAccessException locked) {
                Throwable cause=locked.getMostSpecificCause();
                check(cause instanceof java.sql.SQLException && ((java.sql.SQLException)cause).getErrorCode()==1205,
                        "handoff waits specifically for the original active delivery lock");
            }
        } finally {resumeSend.countDown();delivery.join();}
        CountDownLatch swap=new CountDownLatch(1);
        CompletableFuture<Void> otherRole=CompletableFuture.runAsync(()->{
            awaitSignal(swap);tx.executeWithoutResult(s->staff.claim(officialTicket,5));
        });
        swap.countDown();tx.executeWithoutResult(s->staff.claim(supportTicket,4));otherRole.join();
        check("4".equals(staff.status(support).get("memberId")) && "5".equals(staff.status(official).get("memberId")),
                "opposite role changes and retry of the same QR converge without losing an assignment");
        db.update("UPDATE auc_wechat_notice_event SET due_at=NOW(3) WHERE source_id=902");
        staff.queueUnreadInquiry(903);worker.dispatch();
        check(recipients.equals(List.of("member5","member4")) &&
                db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=902 AND last_code='NO_LONGER_CURRENT'")==1,
                "the deferred old notice is skipped and the next inquiry reaches the replacement once");
    }

    private static void saveSupportTemplate(com.ruoyi.auction.live.CommerceFeatureConfig service,
            org.springframework.transaction.support.TransactionTemplate tx,String template,boolean enabled) {
        Map<String,Object> form=service.read();
        Map<String,Object> templates=new HashMap<>();
        ((Map<?,?>)form.get("templates")).forEach((k,v)->templates.put(k.toString(),v));
        templates.put("supportHandoff",template);
        form.put("templates",templates);
        form.put("wechatEnabled",enabled);
        tx.executeWithoutResult(s->service.save(form,"rotation-check"));
    }

    private static void supportTemplateRotation(LiveStore db,com.ruoyi.auction.live.CommerceFeatureConfig service,
            org.springframework.transaction.support.TransactionTemplate tx) {
        String oldTemplate="test_template_supportHandoff",newTemplate="replacement_support_template";
        db.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,'$.supportHandoffRecipient','5')");
        List<JSONObject> sent=new ArrayList<>();
        WechatNoticeClient client=new WechatNoticeClient(APP,"synthetic",true) {
            @Override JSONObject definition(String id) {return JSONObject.of("content","工单编号：{{character_string1.DATA}}");}
            @Override String send(JSONObject message) {sent.add(message);return "fixture-"+sent.size();}
            @Override String subscription(String openid) {return "following";}
        };
        WechatStaffNotices staff=new WechatStaffNotices(db,client);
        WechatNoticeDelivery worker=new WechatNoticeDelivery(db,tx.getTransactionManager(),client);
        for(int uid=801;uid<=810;uid++) {
            db.update("INSERT INTO auc_user VALUES(?,'访客')",uid);
            db.update("INSERT INTO auc_support_thread VALUES(?,'ai',0,NOW(),0)",uid);
            db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(?,?,'user')",uid,uid);
        }
        for(int uid:List.of(801,802,803,805,809,810)) staff.queueUnreadInquiry(uid);
        // 801 has a follow-up, 802 has none, 803 has since been read.
        db.update("UPDATE auc_support_thread SET admin_read_id=803 WHERE user_id=803");
        for(int uid:List.of(804,806,807,808,810)) db.update("UPDATE auc_support_thread SET state='waiting',state_version=1 WHERE user_id=?",uid);
        db.update("UPDATE auc_support_thread SET state='human',state_version=2 WHERE user_id=806");
        db.update("UPDATE auc_wechat_notice_event SET attempts=1,first_attempt=NOW(3),last_code='UNKNOWN_RECEIPT' WHERE source_id IN (805,808)");
        db.update("UPDATE auc_wechat_notice_event SET status='accepted',attempts=1,first_attempt=NOW(3) WHERE source_id IN (807,810) AND occurrence='1'");
        db.update("UPDATE auc_wechat_notice_event SET occurred_at=NOW(3)-INTERVAL 25 HOUR WHERE source_id=809");
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id) "+
                "SELECT id,'supportHandoff',801,'old-recipient',? FROM auc_wechat_notice_binding WHERE appid=? AND user_id=4",oldTemplate,APP);
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id) "+
                "SELECT id,'sellerOrderPaid',802,'',? FROM auc_wechat_notice_binding WHERE appid=? AND user_id=5",oldTemplate,APP);
        long eventId=db.count("SELECT id FROM auc_wechat_notice_event WHERE occurrence='msg-802'");
        saveSupportTemplate(service,tx,newTemplate,true);
        for(int uid:List.of(801,807,808)) {
            db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(?,?,'user')",uid+100,uid);
            if(uid==801) staff.queueUnreadInquiry(uid); else staff.queueWaitingInquiry(uid,uid+100);
        }
        worker.dispatch();worker.dispatch();
        check(sent.size()==3 && sent.stream().allMatch(m->newTemplate.equals(m.getString("template_id")) && "member5".equals(m.getString("touser"))),
                "replacement sends the two unread inquiries and still-open handoff once to the current recipient");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id IN (801,802,804) AND template_id=? AND status='accepted'",newTemplate)==3 &&
                db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE id=? AND occurrence='msg-802' AND attempts=1",eventId)==1,
                "no follow-up needed and original provider event identity preserved");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id IN (803,806,810) AND status='skipped' AND last_code='NO_LONGER_CURRENT'")==3,
                "fully read, already handled, and later handoff already confirmed with the old template do not send");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id IN (807,808) AND occurrence LIKE 'msg-%'")==0,
                "confirmed or uncertain handoff still covers follow-up in the same unread batch across templates");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE template_id=? AND status='pending' AND "+
                "(source_id IN (805,808,809) OR occurrence='old-recipient' OR (source_id=802 AND event_type='sellerOrderPaid'))",oldTemplate)==5,
                "uncertain receipts, expired messages, other bindings and merchant events retain their original template");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1007,807,'user')");
        db.update("UPDATE auc_support_thread SET admin_read_id=907 WHERE user_id=807");
        staff.queueWaitingInquiry(807,1007);worker.dispatch();
        check(sent.size()==4,"new unread batch after a completed read uses the new template normally");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1100,803,'user')");
        staff.queueUnreadInquiry(803);
        check("等待发送".equals(staff.status("supportHandoffRecipient").get("latest")),"active current template shows queued");
        saveSupportTemplate(service,tx,newTemplate,false);
        check("业务通知已暂停，该条尚未发送".equals(staff.status("supportHandoffRecipient").get("latest")),
                "paused notifications do not appear to be sending");
        saveSupportTemplate(service,tx,"third_support_template",true);
        worker.dispatch();
        check(sent.size()==4 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-1100' AND template_id=? AND attempts=0",newTemplate)==1,
                "change across a disabled interval does not replay old notices on another template");
        check("原模板已停用，该条尚未发送".equals(staff.status("supportHandoffRecipient").get("latest")),
                "unattempted old-template message is distinguished from a pending live delivery");
        db.update("UPDATE auc_wechat_notice_event SET attempts=1,first_attempt=NOW(3),last_code='UNKNOWN_RECEIPT' WHERE occurrence='msg-1100'");
        check("原模板已停用，请核实微信是否收到".equals(staff.status("supportHandoffRecipient").get("latest")),
                "ambiguous old-template receipt prompts verification instead of suggesting that the worker will retry");

        // The customer's send transaction already has an older read view when an administrator changes the template.
        db.update("INSERT INTO auc_user VALUES(811,'访客')");
        db.update("INSERT INTO auc_support_thread VALUES(811,'ai',0,NOW(),0)");
        CountDownLatch oldView=new CountDownLatch(1), saved=new CountDownLatch(1);
        CompletableFuture<Void> inquiry=CompletableFuture.runAsync(()->tx.executeWithoutResult(s->{
            db.one("SELECT user_id FROM auc_support_thread WHERE user_id=811 FOR UPDATE");
            Map<String,Object> configuration=db.one("SELECT payload->>'$.templates.supportHandoff' templateId FROM auc_feature_config WHERE id=1");
            if (!"third_support_template".equals(configuration.get("templateId"))) throw new AssertionError("expected old read view");
            db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1200,811,'user')");
            oldView.countDown();
            awaitSignal(saved);
            staff.queueUnreadInquiry(811);
        }));
        try {
            awaitSignal(oldView);
            saveSupportTemplate(service,tx,"concurrent_support_template",true);
        } finally {
            saved.countDown();
        }
        inquiry.orTimeout(15,TimeUnit.SECONDS).join();
        worker.dispatch();worker.dispatch();
        check(sent.size()==5 && "concurrent_support_template".equals(sent.get(4).getString("template_id")) &&
                db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=811 AND attempts=1 AND status='accepted'")==1,
                "inquiry concurrent with template save uses the committed selection and sends only once");

        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1201,811,'user'),(1202,811,'user')");
        saveSupportTemplate(service,tx,"next_support_template",true);
        int readThrough=0;
        for(int page:List.of(1200,1201)) {
            db.update("UPDATE auc_support_thread SET admin_read_id=? WHERE user_id=811",page);
            staff.advanceUnreadInquiry(811,readThrough,page);
            db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(?,811,'user')",page+100);
            staff.queueUnreadInquiry(811);
            worker.dispatch();
            readThrough=page;
        }
        check(sent.size()==5 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-1200' AND status='accepted' AND provider_id='fixture-5'")==1 &&
                staff.status("supportHandoffRecipient").get("latest").toString().contains("服务号接口已接收"),
                "two partial reads and follow-ups leave original receipt and card intact across template rotation");
        db.update("UPDATE auc_support_thread SET admin_read_id=1301 WHERE user_id=811");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1302,811,'user')");
        staff.queueUnreadInquiry(811);worker.dispatch();
        check(sent.size()==6 && "next_support_template".equals(sent.get(5).getString("template_id")),
                "new inquiry after the entire batch was read sends normally");

        db.update("INSERT INTO auc_user VALUES(812,'访客')");
        db.update("INSERT INTO auc_support_thread VALUES(812,'ai',0,NOW(),0)");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1400,812,'user'),(1401,812,'user')");
        staff.queueUnreadInquiry(812);
        db.update("UPDATE auc_wechat_notice_event SET attempts=1,first_attempt=NOW(3),last_code='UNKNOWN_RECEIPT' WHERE occurrence='msg-1400'");
        saveSupportTemplate(service,tx,"final_support_template",true);
        // Earlier versions could already have queued the remaining anchor; an unattempted duplicate must not escape.
        db.update("INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id) "+
                "SELECT binding_id,event_type,source_id,'msg-1401','final_support_template' FROM auc_wechat_notice_event WHERE occurrence='msg-1400'");
        db.update("UPDATE auc_support_thread SET admin_read_id=1400 WHERE user_id=812");
        staff.advanceUnreadInquiry(812,0,1400);
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1402,812,'user')");
        staff.queueUnreadInquiry(812);worker.dispatch();
        check(sent.size()==6 && "原模板已停用，请核实微信是否收到".equals(staff.status("supportHandoffRecipient").get("latest")) &&
                db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE occurrence='msg-1400' AND attempts=1 AND last_code='UNKNOWN_RECEIPT' AND provider_id IS NULL")==1,
                "partial read does not resend or confirm an ambiguous old-template inquiry");
        retryDuringReadAndTemplateSave(db,service,tx,staff);
    }

    private static void retryDuringReadAndTemplateSave(LiveStore db,com.ruoyi.auction.live.CommerceFeatureConfig service,
            org.springframework.transaction.support.TransactionTemplate tx,WechatStaffNotices staff) {
        List<JSONObject> seen=new ArrayList<>();
        boolean[] loseReceipt={true};
        WechatNoticeClient client=new WechatNoticeClient(APP,"fixture",true) {
            @Override JSONObject definition(String id) {return JSONObject.of("content","工单编号：{{character_string1.DATA}}\n时间：{{time4.DATA}}");}
            @Override String send(JSONObject message) {
                seen.add(message);
                if(loseReceipt[0]) {loseReceipt[0]=false; throw new Failure("UNKNOWN_RECEIPT");}
                return "receipt"+seen.size();
            }
        };
        for(int uid:List.of(813,814,815,816,817,818,819,820,821,822,823)) {
            db.update("INSERT INTO auc_user VALUES(?,'访客')",uid);
            db.update("INSERT INTO auc_support_thread VALUES(?,'ai',0,NOW(),0)",uid);
        }
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1500,813,'user'),(1501,813,'user'),(1502,813,'user')");
        staff.queueUnreadInquiry(813);
        WechatNoticeDelivery worker=new WechatNoticeDelivery(db,tx.getTransactionManager(),client);
        worker.dispatch();
        check(seen.size()==1 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=813 AND last_code='UNKNOWN_RECEIPT'")==1,
                "the first delivery has an unknown provider receipt");
        for(int page:List.of(1500,1501)) {
            db.update("UPDATE auc_support_thread SET admin_read_id=? WHERE user_id=813",page);
            staff.advanceUnreadInquiry(813,page==1500?0:1500,page);
            staff.queueUnreadInquiry(813);
        }
        db.update("UPDATE auc_wechat_notice_event SET due_at=NOW(3) WHERE source_id=813 AND status='pending'");
        worker.dispatch();
        boolean sameTicket=seen.size()==2 && seen.get(0).equals(seen.get(1));
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1600,814,'user')");
        staff.queueUnreadInquiry(814);
        // Commit the administrator's template change exactly between the committed first claim and delivery.
        new WechatNoticeDelivery(db,afterFirstCommit(tx,()->saveSupportTemplate(service,tx,"rotation_during_first_claim",true)),client).dispatch();
        worker.dispatch();
        check(sameTicket,"read cursor advancement preserves the original retry payload and idempotency key");
        check(seen.size()==3 && "rotation_during_first_claim".equals(seen.get(2).getString("template_id")),
                "known unsent first claim goes to the newly configured template exactly once");

        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1700,815,'user'),(1701,815,'user')");
        loseReceipt[0]=true;
        staff.queueUnreadInquiry(815);worker.dispatch();
        db.update("UPDATE auc_support_thread SET admin_read_id=1700 WHERE user_id=815");
        staff.advanceUnreadInquiry(815,0,1700);
        db.update("UPDATE auc_support_thread SET admin_read_id=1701 WHERE user_id=815");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1702,815,'user')");
        staff.queueUnreadInquiry(815);
        db.update("UPDATE auc_wechat_notice_event SET due_at=NOW(3) WHERE source_id=815 AND status='pending'");
        worker.dispatch();
        check(seen.size()==5 && "CS-815-1702".equals(seen.get(4).getJSONObject("data").getJSONObject("character_string1").getString("value")),
                "an entirely read batch cannot retry against a later independent unread batch");

        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1800,816,'user')");
        loseReceipt[0]=true;
        staff.queueUnreadInquiry(816);worker.dispatch();
        db.update("UPDATE auc_wechat_notice_event SET due_at=NOW(3) WHERE source_id=816 AND status='pending'");
        new WechatNoticeDelivery(db,afterFirstCommit(tx,()->saveSupportTemplate(service,tx,"rotation_after_provider_attempt",true)),client).dispatch();
        worker.dispatch();
        check(seen.size()==6 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=816 AND template_id='rotation_during_first_claim' AND attempts>0 AND provider_id IS NULL")==1,
                "a template change during a retry never transfers the previous uncertain delivery to a new template");
        String original="rotation_after_provider_attempt";
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(1900,817,'user')");
        staff.queueUnreadInquiry(817);
        new WechatNoticeDelivery(db,afterFirstCommit(tx,()->saveSupportTemplate(service,tx,original,false)),client).dispatch();
        boolean released=db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=817 AND status='pending' AND attempts=0 AND first_attempt IS NULL")==1;
        // Advance any persisted attempt clock beyond the provider's deduplication window.
        db.update("UPDATE auc_wechat_notice_event SET first_attempt=first_attempt-INTERVAL 11 MINUTE,due_at=NOW(3) WHERE source_id=817");
        saveSupportTemplate(service,tx,original,true);worker.dispatch();
        boolean resumed=seen.size()==7 && original.equals(seen.get(6).getString("template_id"));

        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(2000,818,'user')");
        staff.queueUnreadInquiry(818);
        new WechatNoticeDelivery(db,afterFirstCommit(tx,()->{
            saveSupportTemplate(service,tx,original,true); // Ordinary settings save with the same template.
            saveSupportTemplate(service,tx,"continuous_template_B",true);
            saveSupportTemplate(service,tx,"continuous_template_C",true);
        }),client).dispatch();
        worker.dispatch();
        boolean continuous=db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=818 AND status='accepted' AND template_id='continuous_template_C' AND attempts=1")==1;
        check(released && resumed && continuous,"released paused first lease="+released+", restored same template after 11 minutes="+resumed+", uninterrupted successive template changes="+continuous);
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(2100,819,'user')");
        staff.queueUnreadInquiry(819);
        new WechatNoticeDelivery(db,afterFirstCommit(tx,()->{
            saveSupportTemplate(service,tx,"continuous_template_C",false);
            saveSupportTemplate(service,tx,"unrelated_template_D",true);
        }),client).dispatch();
        worker.dispatch();
        check(seen.size()==8 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=819 AND status='pending' AND template_id='continuous_template_C' AND attempts=0")==1,
                "a disabled interval cannot reroute a still-unsent first claim to a different template");

        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(2200,820,'user'),(2201,821,'user'),(2202,822,'user')");
        staff.queueUnreadInquiry(820);
        try {
            new WechatNoticeDelivery(db,afterFirstCommit(tx,()->{throw new IllegalStateException("fixture worker stopped");}),client).dispatch();
            throw new AssertionError("worker exit hook did not run");
        } catch(IllegalStateException stopped) {
            if(!"fixture worker stopped".equals(stopped.getMessage())) throw stopped;
        }
        staff.queueUnreadInquiry(821);
        db.update("UPDATE auc_wechat_notice_event SET status='sending',attempts=1,first_attempt=NOW(3),last_code=NULL WHERE source_id=821");
        saveSupportTemplate(service,tx,"after_process_restart",true);
        db.update("UPDATE auc_wechat_notice_event SET due_at=NOW(3) WHERE source_id IN (820,821)");
        worker.dispatch();
        check(seen.size()==8 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id IN (820,821) AND status='sending' AND template_id='unrelated_template_D' AND attempts=1")==2 &&
                "原模板已停用，请核实微信是否收到".equals(staff.status("supportHandoffRecipient").get("latest")),
                "a restarted worker cannot transfer an abandoned lease or a legacy claim without a revision");
        staff.queueUnreadInquiry(822);
        new WechatNoticeDelivery(db,afterFirstCommit(tx,()->{
            db.update("UPDATE auc_wechat_notice_event SET due_at=NOW(3) WHERE source_id=822");
            new WechatNoticeDelivery(db,afterFirstCommit(tx,()->saveSupportTemplate(service,tx,"after_another_worker",true)),client).dispatch();
        }),client).dispatch();
        check(seen.size()==8 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=822 AND attempts=2 AND template_id='after_process_restart' AND status='sending'")==1,
                "the paused first worker cannot reset the second worker's committed attempt");
        db.update("INSERT INTO auc_support_message(message_id,user_id,sender_role) VALUES(2300,823,'user')");
        staff.queueUnreadInquiry(823);
        new WechatNoticeDelivery(db,afterFirstCommit(tx,()->{
            saveSupportTemplate(service,tx,"after_another_worker",false);
            db.update("UPDATE auc_wechat_notice_event SET first_attempt=NOW(3)-INTERVAL 11 MINUTE WHERE source_id=823");
            saveSupportTemplate(service,tx,"after_another_worker",true);
        }),client).dispatch();
        check(seen.size()==9 && db.count("SELECT COUNT(*) FROM auc_wechat_notice_event WHERE source_id=823 AND status='accepted' AND attempts=1")==1,
                "an active first worker returning after a long pause starts a fresh provider window before its first request");
    }

    private static org.springframework.transaction.PlatformTransactionManager afterFirstCommit(
            org.springframework.transaction.support.TransactionTemplate tx,Runnable afterCommit) {
        return new org.springframework.transaction.PlatformTransactionManager() {
            boolean first=true;
            public org.springframework.transaction.TransactionStatus getTransaction(org.springframework.transaction.TransactionDefinition def) {
                return tx.getTransactionManager().getTransaction(def);
            }
            public void commit(org.springframework.transaction.TransactionStatus status) {
                tx.getTransactionManager().commit(status);
                if(first) {first=false;afterCommit.run();}
            }
            public void rollback(org.springframework.transaction.TransactionStatus status) {tx.getTransactionManager().rollback(status);}
        };
    }

    private static void awaitSignal(CountDownLatch latch) {
        try {
            if (!latch.await(15,TimeUnit.SECONDS)) throw new AssertionError("timed out synchronizing template rotation");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
    private static void catalogAndReceipt() {
        class Fixture extends WechatNoticeClient {
            Fixture() { super(APP,"synthetic",true); }
            int catalogReads;
            JSONObject receipt;
            @Override JSONObject call(String path,JSONObject body) {
                if(path.startsWith("/cgi-bin/stable_token"))
                    return JSONObject.of("access_token","fixture-token","expires_in",7200);
                if(path.startsWith("/cgi-bin/template/get_all_private_template")) {
                    String id=++catalogReads==1?"old":"new";
                    return JSONObject.of("template_list",List.of(JSONObject.of("template_id",id,"title",id,"content","工单编号：{{character_string1.DATA}}")));
                }
                if(path.startsWith("/cgi-bin/message/template/send")) return receipt;
                throw new AssertionError("Unexpected call");
            }
        }
        Fixture client=new Fixture();
        check(client.definition("old")!=null,"initial template is known to delivery");
        List<Map<String,Object>> list=new WechatStaffNotices(null,client).catalog();
        check(list.size()==1 && "new".equals(list.get(0).get("id")),"staff sees the newly selected template");
        check(client.definition("new")!=null && client.catalogReads==2,"newly listed template is immediately usable without another lookup");
        try { client.definition("old"); throw new AssertionError("removed template survived catalog refresh"); }
        catch (WechatNoticeClient.Failure e) { check("TEMPLATE_NOT_IN_ACCOUNT".equals(e.code),"deleted template no longer available for sending"); }
        for(JSONObject incomplete:List.of(JSONObject.of("msgid","123"),JSONObject.of("errcode",null,"msgid",123),
                JSONObject.of("errcode",0,"msgid"," "),JSONObject.of("errcode",0,"msgid",List.of(123)))) {
            client.receipt=incomplete;
            try {client.send(new JSONObject());throw new AssertionError("Incomplete receipt reported as accepted");}
            catch (WechatNoticeClient.Failure e) {check("UNKNOWN_RECEIPT".equals(e.code),"incomplete receipt stays unconfirmed");}
        }
        client.receipt=JSONObject.of("errcode",0,"msgid",12345678901234L);
        check("12345678901234".equals(client.send(new JSONObject())),"valid provider receipt retains its complete identifier");
    }

    private static void relinkWhileMemberPageOpen(LiveStore db, WechatNoticeBinding binding) {
        org.springframework.transaction.support.TransactionTemplate tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.jdbc.getDataSource()));
        long member=1234;
        db.update("INSERT INTO auc_wechat_notice_binding(appid,user_id,openid) VALUES(?,?,?)",APP,member,"previous_phone");
        String previous=binding.status(member).get("bindingRevision").toString();
        tx.executeWithoutResult(s -> binding.unbind(member,previous));
        db.update("INSERT INTO auc_wechat_notice_binding(appid,user_id,openid) VALUES(?,?,?)",APP,member,"current_phone");
        Map<String,String> auth=binding.begin(member,"current_session");
        binding.callback(state(auth),auth.get("browser"),"current_phone");
        denied(() -> tx.executeWithoutResult(s -> binding.unbind(member,previous)));
        denied(() -> tx.executeWithoutResult(s -> binding.unbind(member,null)));
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_binding WHERE user_id=? AND openid=?",member,"current_phone")==1,
                "old member page preserves the new WeChat binding");
        check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_auth WHERE user_id=? AND openid IS NOT NULL",member)==1,
                "rejected old unlink leaves the current authorization intact");
        String current=binding.status(member).get("bindingRevision").toString();
        tx.executeWithoutResult(s -> binding.unbind(member,current));
        check("0".equals(binding.status(member).get("bindingRevision")), "confirmed current binding can be removed");
    }
    public static void main(String[] args) throws Exception {
        catalogAndReceipt();
        String schema = "wx_notice_check_" + UUID.randomUUID().toString().replace("-","");
        LiveStore server = new LiveStore(new DriverManagerDataSource(URL, "root", ""));
        server.update("CREATE DATABASE " + schema);
        try {
            LiveStore db = new LiveStore(new DriverManagerDataSource(URL + schema, "root", ""));
            setup(db);
            WechatNoticeBinding binding = bindings(db);
            events(db);
            delivery(db);
            binding.unbind(1,binding.status(1).get("bindingRevision").toString());
            check(Boolean.FALSE.equals(binding.status(1).get("bound")), "unbind clears account");
            check(db.count("SELECT COUNT(*) FROM auc_wechat_notice_event")==5, "unbind clears queued recipient messages");
            operations(db);
            staffConfiguration(db);
            relinkWhileMemberPageOpen(db,binding);
            System.out.println("PASS WeChat notice binding and business recipients: " + checks + " checks");
        } finally {
            server.update("DROP DATABASE " + schema);
        }
    }
}
