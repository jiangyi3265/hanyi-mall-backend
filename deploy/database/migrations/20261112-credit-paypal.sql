-- Original PayPal currency and stable idempotency identity for each credit refund.
CREATE TABLE IF NOT EXISTS auc_credit_paypal_refund (
 refund_id BIGINT NOT NULL PRIMARY KEY,
 payment_no VARCHAR(40) NOT NULL,
 amount DECIMAL(14,2) NOT NULL,
 currency VARCHAR(3) NOT NULL DEFAULT 'USD',
 request_id VARCHAR(36) NOT NULL,
 provider_refund_id VARCHAR(100) NULL,
 started_at DATETIME NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'pending',
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_credit_pp_request(request_id),
 UNIQUE KEY uk_credit_pp_provider(provider_refund_id),
 KEY idx_credit_pp_payment(payment_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
