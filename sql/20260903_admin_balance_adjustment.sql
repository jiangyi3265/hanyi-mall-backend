-- 在部署支持后台余额调整的后端前执行。
-- 仅新增审计表，不修改任何会员现有可用余额或冻结余额；可重复执行。
CREATE TABLE IF NOT EXISTS auc_balance_adjustment (
  adjustment_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '余额调整记录ID',
  adjustment_no VARCHAR(40) NOT NULL COMMENT '余额调整单号',
  user_id BIGINT NOT NULL COMMENT '会员ID',
  direction VARCHAR(10) NOT NULL COMMENT 'credit增加/debit扣减',
  amount DECIMAL(14,2) NOT NULL COMMENT '调整金额（正数）',
  balance_before DECIMAL(14,2) NOT NULL COMMENT '调整前可用余额',
  balance_after DECIMAL(14,2) NOT NULL COMMENT '调整后可用余额',
  reason VARCHAR(255) NOT NULL COMMENT '调整原因',
  operator VARCHAR(64) NOT NULL COMMENT '操作管理员',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (adjustment_id),
  UNIQUE KEY uk_auc_balance_adjustment_no (adjustment_no),
  KEY idx_auc_balance_adjustment_user_time (user_id, created_at),
  KEY idx_auc_balance_adjustment_operator_time (operator, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='后台会员余额调整审计';
