SET @sku_pair_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
  AND table_name='auc_cart' AND column_name='accessory_sku_id'), 'SELECT 1',
  'ALTER TABLE auc_cart ADD COLUMN accessory_sku_id BIGINT NOT NULL DEFAULT 0');
PREPARE sku_pair_stmt FROM @sku_pair_ddl;
EXECUTE sku_pair_stmt;
DEALLOCATE PREPARE sku_pair_stmt;

SET @sku_pair_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
  AND table_name='auc_order_item' AND column_name='accessory_sku_id'), 'SELECT 1',
  'ALTER TABLE auc_order_item ADD COLUMN accessory_sku_id BIGINT NOT NULL DEFAULT 0');
PREPARE sku_pair_stmt FROM @sku_pair_ddl;
EXECUTE sku_pair_stmt;
DEALLOCATE PREPARE sku_pair_stmt;

SET @sku_pair_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
  AND table_name='auc_order_item' AND column_name='accessory_label'), 'SELECT 1',
  'ALTER TABLE auc_order_item ADD COLUMN accessory_label VARCHAR(360) NULL');
PREPARE sku_pair_stmt FROM @sku_pair_ddl;
EXECUTE sku_pair_stmt;
DEALLOCATE PREPARE sku_pair_stmt;

SET @sku_pair_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
  AND table_name='auc_order_item' AND column_name='accessory_price'), 'SELECT 1',
  'ALTER TABLE auc_order_item ADD COLUMN accessory_price DECIMAL(14,2) NULL');
PREPARE sku_pair_stmt FROM @sku_pair_ddl;
EXECUTE sku_pair_stmt;
DEALLOCATE PREPARE sku_pair_stmt;

-- Install the new unique key before retiring the narrower historical key.
SET @sku_pair_ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE()
  AND table_name='auc_cart' AND index_name='uk_auc_cart_sku_pair'), 'SELECT 1',
  'ALTER TABLE auc_cart ADD UNIQUE KEY uk_auc_cart_sku_pair (user_id,goods_id,sku_id,accessory_sku_id)');
PREPARE sku_pair_stmt FROM @sku_pair_ddl;
EXECUTE sku_pair_stmt;
DEALLOCATE PREPARE sku_pair_stmt;

SET @sku_pair_ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE()
  AND table_name='auc_cart' AND index_name='uk_auc_cart_user_goods_sku'),
  'ALTER TABLE auc_cart DROP INDEX uk_auc_cart_user_goods_sku', 'SELECT 1');
PREPARE sku_pair_stmt FROM @sku_pair_ddl;
EXECUTE sku_pair_stmt;
DEALLOCATE PREPARE sku_pair_stmt;
