-- 兼容修复前已审核的提现记录：已有审核人但未写入 reviewed_at 时，
-- 使用该次记录最后更新时间作为可追溯的审核时间回填值。
UPDATE auc_withdrawal
SET reviewed_at = updated_at
WHERE status IN ('approved', 'rejected', 'paid')
  AND reviewed_by IS NOT NULL
  AND TRIM(reviewed_by) <> ''
  AND reviewed_at IS NULL;
