-- New live-service orders only. Historical settlements and general wallet balances are unchanged.
CREATE TABLE IF NOT EXISTS live_income_order (
 order_id BIGINT NOT NULL PRIMARY KEY,
 entry_id BIGINT NOT NULL UNIQUE,
 user_id BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL,
 config_revision BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_live_income_user(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_income_account (
 user_id BIGINT NOT NULL PRIMARY KEY,
 available DECIMAL(14,2) NOT NULL DEFAULT 0,
 frozen DECIMAL(14,2) NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_income_withdrawal (
 withdrawal_id BIGINT NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'frozen',
 KEY idx_live_income_withdraw_user(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_income_ledger (
 tx_key VARCHAR(80) NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL,
 balance_after DECIMAL(14,2) NOT NULL,
 remark VARCHAR(255) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_live_income_ledger_user(user_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
