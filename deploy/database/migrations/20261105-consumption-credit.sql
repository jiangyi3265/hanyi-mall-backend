-- Consumption credit is separate from withdrawable merchant/account income.
-- Additive and repeatable. Apply before starting the new backend.
CREATE TABLE IF NOT EXISTS auc_credit_account (
 user_id BIGINT NOT NULL PRIMARY KEY, balance DECIMAL(16,2) NOT NULL DEFAULT 0,
 version INT NOT NULL DEFAULT 0, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_credit_recharge (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, request_key VARCHAR(64) NOT NULL,
 order_id BIGINT NOT NULL UNIQUE, room_id BIGINT NULL, amount DECIMAL(14,2) NOT NULL,
 remaining_amount DECIMAL(14,2) NOT NULL DEFAULT 0, refunding_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 refunded_amount DECIMAL(14,2) NOT NULL DEFAULT 0, status VARCHAR(24) NOT NULL DEFAULT 'pending_payment',
 payment_no VARCHAR(40) NULL UNIQUE, terms_version VARCHAR(120) NOT NULL, rules_version VARCHAR(40) NOT NULL,
 rules_snapshot TEXT NOT NULL, credited_at DATETIME(3) NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY credit_recharge_request(user_id,request_key), KEY credit_recharge_owner(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_credit_allocation (
 order_id BIGINT NOT NULL, recharge_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL, returned_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 PRIMARY KEY(order_id,recharge_id), KEY credit_allocation_owner(user_id,order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_credit_tx (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, tx_no VARCHAR(64) NOT NULL UNIQUE, user_id BIGINT NOT NULL,
 tx_type VARCHAR(30) NOT NULL, direction VARCHAR(10) NOT NULL, amount DECIMAL(14,2) NOT NULL,
 balance_after DECIMAL(16,2) NOT NULL, order_id BIGINT NULL, recharge_id BIGINT NULL,
 remark VARCHAR(255) NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), KEY credit_tx_owner(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_credit_refund (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, recharge_id BIGINT NOT NULL,
 request_key VARCHAR(64) NOT NULL, request_no VARCHAR(20) NULL UNIQUE, amount DECIMAL(14,2) NOT NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'pending', attempts INT NOT NULL DEFAULT 0,
 lease_until DATETIME(3) NULL, next_attempt DATETIME(3) NULL, last_error VARCHAR(255) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), completed_at DATETIME(3) NULL,
 UNIQUE KEY credit_refund_request(user_id,request_key), KEY credit_refund_work(status,next_attempt), KEY credit_refund_batch(recharge_id,status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
