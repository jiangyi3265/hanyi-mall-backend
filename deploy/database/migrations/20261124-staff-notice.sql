SET @staff_notice_ddl = IF(EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='auc_wechat_staff_ticket'), 'SELECT 1', 'CREATE TABLE IF NOT EXISTS auc_wechat_staff_ticket (
 role_key VARCHAR(32) NOT NULL PRIMARY KEY,
 ticket_hash CHAR(64) CHARACTER SET ascii NULL UNIQUE,
 issued_by BIGINT NULL,
 appid VARCHAR(40) NULL,
 expires_at DATETIME(3) NULL,
 claimed_by BIGINT NULL,
 last_test_at DATETIME(3) NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4');
PREPARE staff_notice_table FROM @staff_notice_ddl;
EXECUTE staff_notice_table;
DEALLOCATE PREPARE staff_notice_table;
