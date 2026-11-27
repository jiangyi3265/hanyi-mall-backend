-- Additive, rerunnable. Apply to the business database before deploying the backend.
SET @community_video_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_post' AND COLUMN_NAME = 'video_url'),
  'SELECT 1', 'ALTER TABLE auc_post ADD COLUMN video_url VARCHAR(255) DEFAULT NULL COMMENT ''社区视频地址，审核后公开''');
PREPARE community_video_stmt FROM @community_video_ddl;
EXECUTE community_video_stmt;
DEALLOCATE PREPARE community_video_stmt;
