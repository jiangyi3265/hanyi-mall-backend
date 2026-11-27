-- Recharge promotions are separate from paid principal. Repeatable, additive migration.
CREATE TABLE IF NOT EXISTS auc_credit_bonus (
 recharge_id BIGINT NOT NULL PRIMARY KEY, amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 remaining_amount DECIMAL(14,2) NOT NULL DEFAULT 0, revoked_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 refund_principal DECIMAL(14,2) NOT NULL DEFAULT 0, config_revision BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_credit_bonus_allocation (
 order_id BIGINT NOT NULL, recharge_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL, returned_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 converted_amount DECIMAL(14,2) NOT NULL DEFAULT 0, converted_returned_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 PRIMARY KEY(order_id,recharge_id), KEY credit_bonus_owner(user_id,order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_credit_bonus_refund (
 refund_id BIGINT NOT NULL PRIMARY KEY, principal_amount DECIMAL(14,2) NOT NULL,
 bonus_reclaimed DECIMAL(14,2) NOT NULL, bonus_deducted DECIMAL(14,2) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
