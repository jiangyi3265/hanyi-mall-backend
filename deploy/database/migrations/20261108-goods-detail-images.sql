-- Optional detail gallery, separate from cover/slider images. Safe to run repeatedly.
SET @goods_detail_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE auc_goods ADD COLUMN detail_images MEDIUMTEXT NULL COMMENT ''JSON详情图片数组'' AFTER description',
  'SELECT 1') FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_goods' AND column_name='detail_images');
PREPARE goods_detail_stmt FROM @goods_detail_ddl;
EXECUTE goods_detail_stmt;
DEALLOCATE PREPARE goods_detail_stmt;
