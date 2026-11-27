-- Apply after 20260903_goods_parameters.sql, in the selected business database.
-- Additive, rerunnable; NULL means legacy rules. No historical money or orders are rewritten.
SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_goods' AND COLUMN_NAME='trade_terms'), 'SELECT 1', 'ALTER TABLE auc_goods ADD COLUMN trade_terms JSON DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_order_item' AND COLUMN_NAME='trade_terms'), 'SELECT 1', 'ALTER TABLE auc_order_item ADD COLUMN trade_terms JSON DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_order_item' AND COLUMN_NAME='terms_confirmed'), 'SELECT 1', 'ALTER TABLE auc_order_item ADD COLUMN terms_confirmed TINYINT NOT NULL DEFAULT 0');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_auction' AND COLUMN_NAME='rule_snapshot'), 'SELECT 1', 'ALTER TABLE auc_auction ADD COLUMN rule_snapshot JSON DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_auction' AND COLUMN_NAME='deposit_ratio'), 'SELECT 1', 'ALTER TABLE auc_auction ADD COLUMN deposit_ratio DECIMAL(5,2) DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_order' AND COLUMN_NAME='auction_rules'), 'SELECT 1', 'ALTER TABLE auc_order ADD COLUMN auction_rules JSON DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_order' AND COLUMN_NAME='payment_deadline'), 'SELECT 1', 'ALTER TABLE auc_order ADD COLUMN payment_deadline DATETIME DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_deposit' AND COLUMN_NAME='accepted_rules'), 'SELECT 1', 'ALTER TABLE auc_deposit ADD COLUMN accepted_rules JSON DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_deposit' AND COLUMN_NAME='review_reason'), 'SELECT 1', 'ALTER TABLE auc_deposit ADD COLUMN review_reason VARCHAR(500) DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_deposit' AND COLUMN_NAME='reviewed_by'), 'SELECT 1', 'ALTER TABLE auc_deposit ADD COLUMN reviewed_by VARCHAR(64) DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_deposit' AND COLUMN_NAME='reviewed_at'), 'SELECT 1', 'ALTER TABLE auc_deposit ADD COLUMN reviewed_at DATETIME DEFAULT NULL');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

SET @trade_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_deposit' AND COLUMN_NAME='forfeited_amount'), 'SELECT 1', 'ALTER TABLE auc_deposit ADD COLUMN forfeited_amount DECIMAL(14,2) NOT NULL DEFAULT 0');
PREPARE trade_stmt FROM @trade_ddl;
EXECUTE trade_stmt;
DEALLOCATE PREPARE trade_stmt;

INSERT INTO auc_app_config (config_key,config_value,value_type,description,is_secret)
SELECT 'auction.trade_rules','{"enabled":false,"base":"","refundAt":"","paymentHours":"","penaltyPercent":""}','string','保证金规则：需运营确认计算基准、退还节点、付款期限和扣罚比例后启用；扣罚均经人工核验。',0
WHERE NOT EXISTS (SELECT 1 FROM auc_app_config WHERE config_key='auction.trade_rules');
