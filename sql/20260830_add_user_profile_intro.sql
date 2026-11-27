-- 为现有商城会员补充可编辑的个人简介；兼容不支持 ADD COLUMN IF NOT EXISTS 的 MySQL，可重复执行。
SET @has_profile_intro := (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'auc_user' AND column_name = 'profile_intro'
);
SET @profile_intro_sql := IF(
  @has_profile_intro = 0,
  'ALTER TABLE auc_user ADD COLUMN profile_intro VARCHAR(200) DEFAULT NULL COMMENT ''个人简介'' AFTER gender',
  'SELECT 1'
);
PREPARE profile_intro_statement FROM @profile_intro_sql;
EXECUTE profile_intro_statement;
DEALLOCATE PREPARE profile_intro_statement;
