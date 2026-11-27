-- Additive migration. Existing order, stock, wallet and payment rows are unchanged.
CREATE TABLE IF NOT EXISTS auc_sqb_payment (
  payment_no VARCHAR(40) NOT NULL PRIMARY KEY,
  order_id BIGINT NOT NULL, order_no VARCHAR(40) NOT NULL,
  user_id BIGINT NOT NULL, merchant_id BIGINT NOT NULL,
  environment VARCHAR(10) NOT NULL, expected_terminal_sn VARCHAR(32) NOT NULL, amount DECIMAL(14,2) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'pending', active_order_id BIGINT DEFAULT NULL,
  provider_trade_no VARCHAR(100) DEFAULT NULL, channel_trade_no VARCHAR(64) DEFAULT NULL, payway VARCHAR(8) DEFAULT NULL, payable_until DATETIME(3) NOT NULL,
  paid_at DATETIME(3) DEFAULT NULL, last_checked_at DATETIME(3) DEFAULT NULL,
  lease_until DATETIME(3) DEFAULT NULL, last_error VARCHAR(255) DEFAULT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  UNIQUE KEY uk_sqb_active_order (active_order_id),
  UNIQUE KEY uk_sqb_trade (environment,provider_trade_no),
  KEY idx_sqb_order (order_id,created_at),
  KEY idx_sqb_reconcile (status,last_checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
