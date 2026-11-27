-- Existing local/production databases: preserve merchant application media for later profile display.
-- Uses information_schema so it is safe on MySQL variants without ADD COLUMN IF NOT EXISTS.
SET @merchant_video_column_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_merchant' AND COLUMN_NAME = 'video_url'
);
SET @merchant_video_ddl := IF(
  @merchant_video_column_exists = 0,
  'ALTER TABLE auc_merchant ADD COLUMN video_url VARCHAR(255) DEFAULT NULL AFTER cover_image',
  'SELECT 1'
);
PREPARE merchant_video_stmt FROM @merchant_video_ddl;
EXECUTE merchant_video_stmt;
DEALLOCATE PREPARE merchant_video_stmt;

SET @merchant_artist_type_column_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'auc_merchant' AND COLUMN_NAME = 'artist_type'
);
SET @merchant_artist_type_ddl := IF(
  @merchant_artist_type_column_exists = 0,
  'ALTER TABLE auc_merchant ADD COLUMN artist_type VARCHAR(64) DEFAULT NULL AFTER merchant_type',
  'SELECT 1'
);
PREPARE merchant_artist_type_stmt FROM @merchant_artist_type_ddl;
EXECUTE merchant_artist_type_stmt;
DEALLOCATE PREPARE merchant_artist_type_stmt;
