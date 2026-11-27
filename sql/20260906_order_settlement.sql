-- New orders only: do not backfill historical orders or change any balances.
CREATE TABLE IF NOT EXISTS auc_order_settlement (
  order_id BIGINT NOT NULL,
  order_no VARCHAR(40) NOT NULL,
  merchant_id BIGINT NOT NULL,
  seller_user_id BIGINT NOT NULL,
  order_type VARCHAR(20) NOT NULL,
  gross_amount DECIMAL(14,2) NOT NULL,
  freight_amount DECIMAL(14,2) NOT NULL,
  commission_base DECIMAL(14,2) NOT NULL,
  commission_rate DECIMAL(5,2) NOT NULL,
  commission_amount DECIMAL(14,2) NOT NULL,
  net_amount DECIMAL(14,2) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'pending' COMMENT 'pending/settled/cancelled',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  settled_at DATETIME DEFAULT NULL,
  PRIMARY KEY (order_id),
  KEY idx_settlement_merchant (merchant_id, status, created_at),
  KEY idx_settlement_seller (seller_user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单收货结算快照与佣金账本';
