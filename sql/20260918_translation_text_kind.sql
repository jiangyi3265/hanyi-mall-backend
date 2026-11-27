-- 译文队列按「文字类型」选提示词：人名、店名、机构名、地区走专门的名称提示，其余文案沿用商品描述提示。
-- 附加式、可重复执行：只新增一列，不改写商品、订单或结算数据。前置：20260915_goods_translation_resilience.sql。执行完成后再部署本次后端 JAR。
-- 已缓存的行一律记为 copy；新 JAR 的后台扫描再次见到它们是名称字段时，会自动改记 name 并重新排队（见 GoodsTranslationMapper.enqueue）。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_goods_translation' AND column_name='text_kind')=0,
  'ALTER TABLE auc_goods_translation ADD COLUMN text_kind VARCHAR(16) NOT NULL DEFAULT ''copy'' COMMENT ''copy=描述文案，name=人名/店名/机构名/地区'' AFTER seq', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;
