-- Additive. Live auction deposits are paid through checkout and returned to the original payment route.
-- One row per deposit order: pending -> held -> applied / forfeited / refund_pending -> refunded (or closed, review).
CREATE TABLE IF NOT EXISTS live_deposit_order (
 order_id BIGINT NOT NULL PRIMARY KEY, auction_id BIGINT NOT NULL, user_id BIGINT NOT NULL, amount DECIMAL(14,2) NOT NULL,
 accepted_rules JSON NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'pending', deposit_id BIGINT NULL UNIQUE,
 payment_no VARCHAR(40) NULL, channel VARCHAR(20) NULL, request_no VARCHAR(20) NOT NULL UNIQUE, reason VARCHAR(255) NULL,
 last_error VARCHAR(255) NULL, attempts INT NOT NULL DEFAULT 0, lease_until DATETIME(3) NULL, next_attempt DATETIME(3) NULL,
 completed_at DATETIME(3) NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY live_deposit_order_lot(auction_id,user_id,status), KEY live_deposit_order_work(status,next_attempt)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
