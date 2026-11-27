-- Historical SKU names fall back to the original specification on read.
SET @sku_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE auc_goods_sku ADD COLUMN group_type VARCHAR(16) NOT NULL DEFAULT ''main''', 'SELECT 1')
  FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_goods_sku' AND column_name='group_type');
PREPARE sku_stmt FROM @sku_ddl;
EXECUTE sku_stmt;
DEALLOCATE PREPARE sku_stmt;

SET @sku_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE auc_goods_sku ADD COLUMN option_name VARCHAR(120) NULL', 'SELECT 1')
  FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_goods_sku' AND column_name='option_name');
PREPARE sku_stmt FROM @sku_ddl;
EXECUTE sku_stmt;
DEALLOCATE PREPARE sku_stmt;

SET @sku_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE auc_order_item ADD COLUMN group_type VARCHAR(16) NULL', 'SELECT 1')
  FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_order_item' AND column_name='group_type');
PREPARE sku_stmt FROM @sku_ddl;
EXECUTE sku_stmt;
DEALLOCATE PREPARE sku_stmt;

SET @sku_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE auc_order_item ADD COLUMN option_name VARCHAR(120) NULL', 'SELECT 1')
  FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_order_item' AND column_name='option_name');
PREPARE sku_stmt FROM @sku_ddl;
EXECUTE sku_stmt;
DEALLOCATE PREPARE sku_stmt;
