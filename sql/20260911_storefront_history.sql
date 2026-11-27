-- Keep trading state and history intact; removing a listing only changes public visibility.
SET @visibility_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auc_goods' AND COLUMN_NAME='storefront_hidden');
SET @visibility_ddl = IF(@visibility_exists=0,
  'ALTER TABLE auc_goods ADD COLUMN storefront_hidden TINYINT NOT NULL DEFAULT 0 COMMENT ''店铺展示已删除，交易记录保留''',
  'SELECT 1');
PREPARE visibility_stmt FROM @visibility_ddl;
EXECUTE visibility_stmt;
DEALLOCATE PREPARE visibility_stmt;
