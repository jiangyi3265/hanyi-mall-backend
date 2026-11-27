-- 用户视频投稿审核状态与驳回原因，可重复执行。
SET @reject_reason_exists = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_content' AND COLUMN_NAME = 'reject_reason'
);
SET @reject_reason_sql = IF(
  @reject_reason_exists = 0,
  'ALTER TABLE auc_content ADD COLUMN reject_reason VARCHAR(500) DEFAULT NULL COMMENT ''审核驳回原因'' AFTER status',
  'SELECT 1'
);
PREPARE reject_reason_statement FROM @reject_reason_sql;
EXECUTE reject_reason_statement;
DEALLOCATE PREPARE reject_reason_statement;

UPDATE auc_content
SET status = 'pending'
WHERE content_type = 'video'
  AND submitter_user_id IS NOT NULL
  AND status = 'draft';
