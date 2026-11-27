-- Additive migration. No existing passwords or balances are changed.
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_user' AND column_name='password_change_required')=0,
  'ALTER TABLE auc_user ADD COLUMN password_change_required TINYINT NOT NULL DEFAULT 0, ADD COLUMN temporary_password_expires_at DATETIME NULL', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;

CREATE TABLE IF NOT EXISTS auc_password_reset_audit (
  audit_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  request_id BIGINT NULL,
  operator VARCHAR(64) NOT NULL,
  reason VARCHAR(255) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (audit_id),
  UNIQUE KEY uk_password_reset_request (request_id),
  KEY idx_password_reset_user (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Password reset audit; never stores passwords';
