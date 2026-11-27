-- Apply before deploying backend. Existing goods remain valid without a video.
SET @goods_video_ddl := IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_goods' AND COLUMN_NAME = 'video_url'),
  'SELECT 1', 'ALTER TABLE auc_goods ADD COLUMN video_url VARCHAR(255) DEFAULT NULL COMMENT ''藏品实拍视频，审核后公开''');
PREPARE goods_video_stmt FROM @goods_video_ddl;
EXECUTE goods_video_stmt;
DEALLOCATE PREPARE goods_video_stmt;
