-- Run in the existing business database BEFORE deploying the new backend.
-- Additive and rerunnable. Keep historical values NULL; do not infer old order snapshots from current goods.
SET @goods_param_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_goods' AND COLUMN_NAME = 'weight_grams'),
  'SELECT 1', 'ALTER TABLE auc_goods ADD COLUMN weight_grams DECIMAL(12,3) DEFAULT NULL COMMENT ''单件重量，克(g)，不含运输包装''');
PREPARE goods_param_stmt FROM @goods_param_ddl;
EXECUTE goods_param_stmt;
DEALLOCATE PREPARE goods_param_stmt;

SET @goods_param_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_goods' AND COLUMN_NAME = 'art_category'),
  'SELECT 1', 'ALTER TABLE auc_goods ADD COLUMN art_category VARCHAR(32) DEFAULT NULL COMMENT ''艺术品品种''');
PREPARE goods_param_stmt FROM @goods_param_ddl;
EXECUTE goods_param_stmt;
DEALLOCATE PREPARE goods_param_stmt;

SET @goods_param_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_order_item' AND COLUMN_NAME = 'size_text'),
  'SELECT 1', 'ALTER TABLE auc_order_item ADD COLUMN size_text VARCHAR(80) DEFAULT NULL COMMENT ''下单时尺寸快照''');
PREPARE goods_param_stmt FROM @goods_param_ddl;
EXECUTE goods_param_stmt;
DEALLOCATE PREPARE goods_param_stmt;

SET @goods_param_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_order_item' AND COLUMN_NAME = 'weight_grams'),
  'SELECT 1', 'ALTER TABLE auc_order_item ADD COLUMN weight_grams DECIMAL(12,3) DEFAULT NULL COMMENT ''下单时重量快照，克(g)''');
PREPARE goods_param_stmt FROM @goods_param_ddl;
EXECUTE goods_param_stmt;
DEALLOCATE PREPARE goods_param_stmt;

SET @goods_param_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_order_item' AND COLUMN_NAME = 'art_category'),
  'SELECT 1', 'ALTER TABLE auc_order_item ADD COLUMN art_category VARCHAR(32) DEFAULT NULL COMMENT ''下单时品种快照''');
PREPARE goods_param_stmt FROM @goods_param_ddl;
EXECUTE goods_param_stmt;
DEALLOCATE PREPARE goods_param_stmt;

SET @goods_param_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_order_item' AND COLUMN_NAME = 'goods_version'),
  'SELECT 1', 'ALTER TABLE auc_order_item ADD COLUMN goods_version INT DEFAULT NULL COMMENT ''下单时商品版本，NULL为历史未留存''');
PREPARE goods_param_stmt FROM @goods_param_ddl;
EXECUTE goods_param_stmt;
DEALLOCATE PREPARE goods_param_stmt;
