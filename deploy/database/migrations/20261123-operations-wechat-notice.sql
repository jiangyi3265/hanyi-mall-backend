-- Run after 20261120-wechat-notice.sql. These additional triggers only enqueue for configured, bound staff.
CREATE TRIGGER IF NOT EXISTS auc_notice_official_shop_paid
AFTER UPDATE ON auc_order FOR EACH ROW
INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id)
SELECT b.id,'sellerOrderPaid',NEW.order_id,'official',cfg.payload->>'$.templates.sellerOrderPaid'
FROM auc_platform_shop p
JOIN auc_feature_config cfg ON cfg.id=1
JOIN auc_wechat_notice_binding b ON b.appid=cfg.payload->>'$.wechatAppId'
  AND b.user_id=CAST(NULLIF(cfg.payload->>'$.officialOrderRecipient','') AS UNSIGNED)
WHERE p.shop_id=1 AND p.merchant_id=NEW.merchant_id AND NEW.order_type IN ('normal','auction')
  AND OLD.paid_at IS NULL AND NEW.paid_at IS NOT NULL AND NEW.status IN ('paid','pending_shipment')
  AND cfg.payload->'$.wechatEnabled'=CAST('true' AS JSON) AND CHAR_LENGTH(cfg.payload->>'$.templates.sellerOrderPaid') BETWEEN 10 AND 128
ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id;

CREATE TRIGGER IF NOT EXISTS auc_notice_support_handoff
AFTER UPDATE ON auc_support_thread FOR EACH ROW
INSERT INTO auc_wechat_notice_event(binding_id,event_type,source_id,occurrence,template_id)
SELECT b.id,'supportHandoff',NEW.user_id,CAST(NEW.state_version AS CHAR),cfg.payload->>'$.templates.supportHandoff'
FROM auc_feature_config cfg
JOIN auc_wechat_notice_binding b ON b.appid=cfg.payload->>'$.wechatAppId'
  AND b.user_id=CAST(NULLIF(cfg.payload->>'$.supportHandoffRecipient','') AS UNSIGNED)
WHERE cfg.id=1 AND OLD.state<>'waiting' AND NEW.state='waiting'
  AND cfg.payload->'$.wechatEnabled'=CAST('true' AS JSON) AND CHAR_LENGTH(cfg.payload->>'$.templates.supportHandoff') BETWEEN 10 AND 128
ON DUPLICATE KEY UPDATE id=auc_wechat_notice_event.id;
