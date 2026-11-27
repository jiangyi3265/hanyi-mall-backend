-- 兼容修复前已处理的反馈：历史记录已有回复但未写入 replied_at 时，
-- 使用该次记录最后更新时间作为可追溯的回复时间回填值。
UPDATE auc_feedback
SET replied_at = updated_at
WHERE status = 'resolved'
  AND reply IS NOT NULL
  AND TRIM(reply) <> ''
  AND replied_at IS NULL;
