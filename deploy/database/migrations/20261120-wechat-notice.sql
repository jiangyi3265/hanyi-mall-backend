CREATE TABLE IF NOT EXISTS auc_wechat_notice_binding (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  appid VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  openid VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  bound_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY uq_notice_member (appid,user_id),
  UNIQUE KEY uq_notice_wechat (appid,openid)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS auc_wechat_notice_auth (
  state_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  browser_hash CHAR(64) NOT NULL,
  session_hash CHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  appid VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  openid VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
  exchanged TINYINT NOT NULL DEFAULT 0,
  expires_at DATETIME(3) NOT NULL,
  UNIQUE KEY uq_notice_auth_member (appid,user_id),
  KEY ix_notice_auth_expiry (expires_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS auc_wechat_notice_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  binding_id BIGINT NOT NULL,
  event_type VARCHAR(32) CHARACTER SET ascii NOT NULL,
  source_id BIGINT NOT NULL,
  occurrence VARCHAR(64) CHARACTER SET ascii NOT NULL DEFAULT '',
  template_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'pending',
  attempts TINYINT NOT NULL DEFAULT 0,
  first_attempt DATETIME(3) NULL,
  due_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  last_code VARCHAR(32) NULL,
  provider_id VARCHAR(64) NULL,
  KEY ix_notice_dispatch (status,due_at,id),
  occurred_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY uq_notice_event (binding_id,event_type,source_id,occurrence),
  KEY ix_notice_event_time (occurred_at),
  CONSTRAINT fk_notice_recipient FOREIGN KEY(binding_id) REFERENCES auc_wechat_notice_binding(id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- All events belong to an opted-in binding. Store references only, in the business transaction.
-- The schemas for live appraisals and bookings must already exist. MySQL 8.0.29+.


CREATE TRIGGER IF NOT EXISTS auc_notice_shop_paid
AFTER UPDATE ON auc_order FOR EACH ROW
INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id)
SELECT b.id,'sellerOrderPaid',NEW.order_id,'',JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.sellerOrderPaid'))
FROM auc_order_settlement s JOIN auc_merchant m ON m.merchant_id=NEW.merchant_id AND m.user_id=s.seller_user_id
JOIN auc_wechat_notice_binding b ON b.user_id=m.user_id
JOIN auc_feature_config cfg ON cfg.id=1 AND b.appid=JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.wechatAppId'))
WHERE JSON_EXTRACT(cfg.payload,'$.wechatEnabled')=CAST('true' AS JSON) AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.sellerOrderPaid'))) BETWEEN 10 AND 128
  AND s.order_id=NEW.order_id AND NEW.order_type IN ('normal','auction')
  AND NOT EXISTS (SELECT 1 FROM auc_platform_shop p WHERE p.shop_id=1 AND p.merchant_id=NEW.merchant_id)
  AND OLD.paid_at IS NULL AND NEW.paid_at IS NOT NULL AND NEW.status IN ('paid','pending_shipment')
ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id;

CREATE TRIGGER IF NOT EXISTS auc_notice_shipped
AFTER UPDATE ON auc_order FOR EACH ROW
INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id)
SELECT b.id,'orderShipped',NEW.order_id,'',JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.orderShipped'))
FROM auc_wechat_notice_binding b
JOIN auc_feature_config cfg ON cfg.id=1 AND b.appid=JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.wechatAppId'))
WHERE JSON_EXTRACT(cfg.payload,'$.wechatEnabled')=CAST('true' AS JSON) AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.orderShipped'))) BETWEEN 10 AND 128
  AND b.user_id=NEW.user_id AND NEW.order_type IN ('normal','auction') AND NEW.status='shipped'
  AND OLD.shipped_at IS NULL AND NEW.shipped_at IS NOT NULL
ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id;

CREATE TRIGGER IF NOT EXISTS auc_notice_expert_paid
AFTER UPDATE ON live_entry FOR EACH ROW
INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id)
SELECT b.id,'expertAppraisalPaid',NEW.id,'',JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.expertAppraisalPaid'))
FROM live_income_order i JOIN auc_wechat_notice_binding b ON b.user_id=i.user_id
JOIN live_room r ON r.id=NEW.room_id
JOIN auc_feature_config cfg ON cfg.id=1 AND b.appid=JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.wechatAppId'))
WHERE JSON_EXTRACT(cfg.payload,'$.wechatEnabled')=CAST('true' AS JSON) AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.expertAppraisalPaid'))) BETWEEN 10 AND 128
  AND i.order_id=NEW.order_id AND i.entry_id=NEW.id AND OLD.paid_at IS NULL AND NEW.paid_at IS NOT NULL
  AND ((NEW.kind='paid' AND NEW.status='waiting' AND r.mode='appraisal' AND r.status='live' AND r.host_user_id=i.user_id)
    OR (NEW.kind='image' AND NEW.status='review_queue'))
ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id;

CREATE TRIGGER IF NOT EXISTS auc_notice_report
AFTER INSERT ON live_appraisal_report_version FOR EACH ROW
INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id)
SELECT b.id,'customerReportReady',NEW.entry_id,'',JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.customerReportReady'))
FROM live_entry e JOIN auc_wechat_notice_binding b ON b.user_id=e.user_id
JOIN auc_feature_config cfg ON cfg.id=1 AND b.appid=JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.wechatAppId'))
WHERE JSON_EXTRACT(cfg.payload,'$.wechatEnabled')=CAST('true' AS JSON) AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.customerReportReady'))) BETWEEN 10 AND 128
  AND e.id=NEW.entry_id AND NEW.version=1
ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id;

CREATE TRIGGER IF NOT EXISTS auc_notice_booking
AFTER INSERT ON live_expert_booking FOR EACH ROW
INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id)
SELECT b.id,'expertBookingConfirmed',NEW.slot_id,CAST(NEW.viewer_id AS CHAR),JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.expertBookingConfirmed'))
FROM live_expert_slot s JOIN auc_wechat_notice_binding b ON b.user_id=s.expert_id
JOIN auc_feature_config cfg ON cfg.id=1 AND b.appid=JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.wechatAppId'))
WHERE JSON_EXTRACT(cfg.payload,'$.wechatEnabled')=CAST('true' AS JSON) AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.expertBookingConfirmed'))) BETWEEN 10 AND 128
  AND s.id=NEW.slot_id
ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id;

CREATE TRIGGER IF NOT EXISTS auc_notice_room_started
AFTER UPDATE ON live_room FOR EACH ROW
INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id)
SELECT b.id,'liveStarted',NEW.id,CAST(NEW.started_at AS CHAR),JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.liveStarted'))
FROM live_room_subscription s JOIN auc_wechat_notice_binding b ON b.user_id=s.user_id
JOIN auc_feature_config cfg ON cfg.id=1 AND b.appid=JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.wechatAppId'))
WHERE JSON_EXTRACT(cfg.payload,'$.wechatEnabled')=CAST('true' AS JSON) AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(cfg.payload,'$.templates.liveStarted'))) BETWEEN 10 AND 128
  AND s.room_id=NEW.id AND s.active=1 AND OLD.status<>'live' AND NEW.status='live' AND NEW.started_at IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM live_restriction r WHERE r.room_id IN (0,NEW.id) AND r.user_id=s.user_id AND r.blocked=1)
ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id;
