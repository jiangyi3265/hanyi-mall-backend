-- Optional video-to-goods association. Existing videos remain unlinked.
SET @video_goods_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_content' AND column_name='related_goods_id');
SET @video_goods_sql=IF(@video_goods_exists=0,'ALTER TABLE auc_content ADD COLUMN related_goods_id BIGINT DEFAULT NULL COMMENT ''视频关联商品''','SELECT 1');
PREPARE video_goods_stmt FROM @video_goods_sql;
EXECUTE video_goods_stmt;
DEALLOCATE PREPARE video_goods_stmt;
