-- 视频投稿归属与“我的视频”查询支持，可重复执行。
SET @column_exists = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_content' AND COLUMN_NAME = 'submitter_user_id'
);
SET @column_sql = IF(
  @column_exists = 0,
  'ALTER TABLE auc_content ADD COLUMN submitter_user_id BIGINT DEFAULT NULL COMMENT ''投稿会员'' AFTER content_id',
  'SELECT 1'
);
PREPARE column_statement FROM @column_sql;
EXECUTE column_statement;
DEALLOCATE PREPARE column_statement;

SET @index_exists = (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_content' AND INDEX_NAME = 'idx_auc_content_submitter'
);
SET @index_sql = IF(
  @index_exists = 0,
  'ALTER TABLE auc_content ADD INDEX idx_auc_content_submitter (submitter_user_id, content_type, created_at)',
  'SELECT 1'
);
PREPARE index_statement FROM @index_sql;
EXECUTE index_statement;
DEALLOCATE PREPARE index_statement;
