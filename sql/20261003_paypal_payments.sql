-- Additive and repeatable. No historical balances/orders are rewritten.
CREATE TABLE IF NOT EXISTS auc_paypal_payment (
  payment_no VARCHAR(40) NOT NULL PRIMARY KEY,
  order_id BIGINT NOT NULL, order_no VARCHAR(40) NOT NULL, user_id BIGINT NOT NULL, merchant_id BIGINT NOT NULL,
  environment VARCHAR(10) NOT NULL, expected_merchant_id VARCHAR(100) NOT NULL,
  original_amount DECIMAL(14,2) NOT NULL, amount DECIMAL(14,2) NOT NULL, currency CHAR(3) NOT NULL,
  exchange_rate DECIMAL(20,10) NOT NULL, rate_updated_at DATETIME(3) NOT NULL,
  quote_expires_at DATETIME(3) NOT NULL, payable_until DATETIME(3) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'quoted', active_order_id BIGINT DEFAULT NULL,
  provider_order_id VARCHAR(100) DEFAULT NULL, capture_id VARCHAR(100) DEFAULT NULL, refund_id VARCHAR(100) DEFAULT NULL,
  create_request_id VARCHAR(36) NOT NULL, capture_request_id VARCHAR(36) NOT NULL, refund_request_id VARCHAR(36) NOT NULL,
  lease_until DATETIME(3) DEFAULT NULL, capture_started_at DATETIME(3) DEFAULT NULL, refund_started_at DATETIME(3) DEFAULT NULL,
  captured_at DATETIME(3) DEFAULT NULL, refunded_at DATETIME(3) DEFAULT NULL, last_reconciled_at DATETIME(3) DEFAULT NULL,
  last_error VARCHAR(255) DEFAULT NULL, refund_reason VARCHAR(255) DEFAULT NULL, refund_operator VARCHAR(64) DEFAULT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  UNIQUE KEY uk_paypal_active_order (active_order_id),
  UNIQUE KEY uk_paypal_provider_order (environment, provider_order_id),
  UNIQUE KEY uk_paypal_capture (environment, capture_id),
  UNIQUE KEY uk_paypal_refund (environment, refund_id),
  KEY idx_paypal_order (order_id, created_at), KEY idx_paypal_reconcile (status, last_reconciled_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_paypal_event (
  environment VARCHAR(10) NOT NULL, event_id VARCHAR(100) NOT NULL, event_type VARCHAR(100) NOT NULL,
  payload MEDIUMTEXT NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'pending', attempts INT NOT NULL DEFAULT 0,
  last_error VARCHAR(255) DEFAULT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (environment,event_id), KEY idx_paypal_event_pending (status,updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
