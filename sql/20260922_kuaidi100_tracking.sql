-- 快递100物流查询与订阅推送字段。
-- Key/Customer 不写入数据库，由部署人员放入服务器环境变量：
-- KUAIDI100_KEY、KUAIDI100_CUSTOMER、KUAIDI100_CALLBACK_URL。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_shipment' AND column_name='trace_state')=0,
  'ALTER TABLE auc_shipment ADD COLUMN trace_state VARCHAR(32) DEFAULT NULL AFTER trace_json', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_shipment' AND column_name='trace_message')=0,
  'ALTER TABLE auc_shipment ADD COLUMN trace_message VARCHAR(255) DEFAULT NULL AFTER trace_state', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_shipment' AND column_name='provider_salt')=0,
  'ALTER TABLE auc_shipment ADD COLUMN provider_salt VARCHAR(64) DEFAULT NULL AFTER trace_message', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_shipment' AND column_name='subscription_status')=0,
  'ALTER TABLE auc_shipment ADD COLUMN subscription_status VARCHAR(32) DEFAULT NULL AFTER provider_salt', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_shipment' AND column_name='last_queried_at')=0,
  'ALTER TABLE auc_shipment ADD COLUMN last_queried_at DATETIME DEFAULT NULL AFTER subscription_status', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_shipment' AND column_name='last_pushed_at')=0,
  'ALTER TABLE auc_shipment ADD COLUMN last_pushed_at DATETIME DEFAULT NULL AFTER last_queried_at', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
