-- 平台自营内容（auc_content）英文译文管线。附加式、可重复执行：不新增表、不新增列、不改写任何内容数据。
-- 前置：sql/20260914_goods_translations.sql（建 auc_goods_translation / auc_translation_usage 两张表）
--       与 sql/20260915_goods_translation_resilience.sql（priority / seq / 毫秒 updated_at / 取任务索引）。
--
-- 为什么没有 DDL 需要新增：
--   1) 译文仍然存进 auc_goods_translation，按 source_hash 主键。内容侧的哈希前缀是 'content-en-v1'，
--      商品侧仍是 'goods-en-v1'，两者是**不同的摘要输入**，所以同一段中文在两种资源下落在两行，不会串味，
--      也不需要在表上加"资源类型"列。既有商品译文的哈希一个字节都没变，缓存不作废。
--   2) 配额仍然走 auc_translation_usage，商品与内容共用同一个 GOODS_TRANSLATION_DAILY_CHARACTERS 日上限。
--   3) 区分平台自营与商家投稿用的是 auc_content 里已有的 submitter_user_id（NULL=运营后台录入）。
--
-- 唯一的可选优化就是下面这条索引。

-- 取任务 SQL 是：
--   WHERE submitter_user_id IS NULL AND status='published' AND content_id > ? ORDER BY content_id LIMIT 40
-- 现有的 idx_auc_content_submitter (submitter_user_id, content_type, created_at) 只能过滤第一列，
-- status 与 content_id 都落不到索引上，扫描每 5 秒跑一次，内容表长大后会变成全表扫 + filesort。
-- 这条复合索引让它退化成一次范围扫描，且 ORDER BY content_id 直接走索引顺序，不再排序。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema=DATABASE() AND table_name='auc_content' AND index_name='idx_auc_content_translation')=0,
  'ALTER TABLE auc_content ADD KEY idx_auc_content_translation (submitter_user_id, status, content_id)', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;

-- 回滚：删掉上面这条索引即可（DROP INDEX idx_auc_content_translation ON auc_content;）。
-- 回滚后端 JAR 不需要动数据库：内容译文只是 auc_goods_translation 里多出来的若干 source_hash 行，
-- 旧版本 JAR 读不到也不受影响（商品侧的哈希永远算不出这些 key）。
-- 注意：表里没有"资源类型"列，无法按 SQL 把内容译文单独挑出来删。要让某条内容重翻，
-- 就改它的文案（新原文 = 新哈希，自动重排队），或按 source_text 精确定位后删除对应行。
