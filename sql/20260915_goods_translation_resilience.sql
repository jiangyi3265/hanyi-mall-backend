-- 商品译文队列的抗故障与调度改造。附加式、可重复执行：只新增列与索引，不改写商品、订单或结算数据。
-- 前置：先执行 sql/20260914_goods_translations.sql 建表。执行完成后再部署本次后端 JAR。

-- 1) priority：/app/goods/translations 实时入队的行标 1，后台回填扫描保持 0。
--    没有这一列时 pending() 是纯 FIFO，新上架商品严格排在全部存量之后，用户点开的商品永远轮不到。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_goods_translation' AND column_name='priority')=0,
  'ALTER TABLE auc_goods_translation ADD COLUMN priority TINYINT NOT NULL DEFAULT 0 COMMENT ''0=后台回填，1=前台实时请求''', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;

-- 2) seq：同一商品内的字段与分块序号，短字段在前、正文在后
--    （title 1000 < subtitle 2000 < material 3000 < sizeText 4000 < artCategory 5000 < sceneText 6000 < subjectText 7000 < description 8000，个位部分是分块下标）。
--    0 表示本次改造之前入队、序号未知的历史行；代码在下一次入队时会把它补上。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_goods_translation' AND column_name='seq')=0,
  'ALTER TABLE auc_goods_translation ADD COLUMN seq INT NOT NULL DEFAULT 0 COMMENT ''字段与分块序号，短字段先翻，0=历史行''', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;

-- 3) updated_at 升到毫秒。原来是整秒：同一批分块全部并列，排序实际落到 source_hash（SHA-256）≈ 随机洗牌，
--    这正是「标题转了、正文没转」的直接成因。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_goods_translation' AND column_name='updated_at' AND datetime_precision=3)=0,
  'ALTER TABLE auc_goods_translation MODIFY COLUMN updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;

-- 4) pending() 的取任务索引：先用 status+attempts 过滤，再覆盖 ORDER BY priority DESC,updated_at,seq 的排序列，
--    避免队列表长大后每 5 秒一次全表扫描 + filesort。原 idx_translation_queue(status,retry_at) 保留不动。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema=DATABASE() AND table_name='auc_goods_translation' AND index_name='idx_translation_dispatch')=0,
  'ALTER TABLE auc_goods_translation ADD KEY idx_translation_dispatch (status, attempts, priority, updated_at, seq)', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;

-- 5) 历史行兜底：本次之前入队的行没有 priority/seq，新列的 DEFAULT 已经覆盖；这里只把
--    「改造之前因为基础设施故障被判死」的行放回队列，让修好密钥后不需要人工介入。
--    （代码里的 revive() 之后每小时自动做一次同样的事，条件是失败已超过 6 小时。）
UPDATE auc_goods_translation SET status='pending',attempts=0,retry_at=NULL,lease_token=NULL
WHERE status='failed' OR attempts>=5;

-- 6) 运维手工重置（不在本脚本自动执行，避免重复跑时重复花钱）。
--    更换 GOODS_TRANSLATION_API_KEY、修复网络或供应商侧问题之后执行：
--    UPDATE auc_goods_translation SET status='pending',attempts=0,retry_at=NULL,lease_token=NULL
--      WHERE status IN ('failed','skipped') OR attempts>=5;
--    当天配额被误扣光时清零（只影响限额计数，不影响已缓存译文）：
--    UPDATE auc_translation_usage SET source_characters=0 WHERE usage_day=CURRENT_DATE();
--    回滚本次改造只需回滚 JAR：新增的 priority/seq 列与 'skipped' 状态对旧代码无害，旧代码只是不再读它们。
