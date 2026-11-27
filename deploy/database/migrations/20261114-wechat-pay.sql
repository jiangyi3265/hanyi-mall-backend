-- WeChat direct payments are disabled until credentials and merchant domains are configured.
CREATE TABLE IF NOT EXISTS auc_wechat_payment (
 payment_no VARCHAR(32) PRIMARY KEY,
 order_id BIGINT NOT NULL, user_id BIGINT NOT NULL, merchant_id BIGINT NOT NULL,
 active_order_id BIGINT NULL, expected_mchid VARCHAR(32) NOT NULL, expected_appid VARCHAR(32) NOT NULL,
 amount DECIMAL(14,2) NOT NULL, mode VARCHAR(8) NOT NULL, openid VARCHAR(128) NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'pending', provider_trade_no VARCHAR(64) NULL,
 prepay_token TEXT NULL, payable_until DATETIME(3) NOT NULL,
 lease_until DATETIME(3) NULL, last_checked_at DATETIME(3) NULL, last_error VARCHAR(255) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_wechat_active(active_order_id), UNIQUE KEY uk_wechat_trade(provider_trade_no), KEY idx_wechat_due(status,last_checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_wechat_refund (
 request_no VARCHAR(64) PRIMARY KEY, payment_no VARCHAR(32) NOT NULL, amount DECIMAL(14,2) NOT NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'pending', provider_refund_no VARCHAR(64) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 KEY idx_wechat_refund(payment_no,status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_wechat_identity (
 user_id BIGINT NOT NULL, appid VARCHAR(32) NOT NULL, openid VARCHAR(128) NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3), PRIMARY KEY(user_id,appid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_wechat_oauth (
 state_hash CHAR(64) PRIMARY KEY, browser_hash CHAR(64) NOT NULL, token_hash CHAR(64) NOT NULL,
 user_id BIGINT NOT NULL, order_id BIGINT NOT NULL, appid VARCHAR(32) NOT NULL, expires_at DATETIME(3) NOT NULL,
 openid VARCHAR(128) NULL, used TINYINT NOT NULL DEFAULT 0, KEY idx_wechat_oauth_expiry(expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
