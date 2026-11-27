
CREATE TABLE IF NOT EXISTS auc_shop_funds (
 merchant_id BIGINT NOT NULL PRIMARY KEY,
 available DECIMAL(14,2) NOT NULL DEFAULT 0, frozen DECIMAL(14,2) NOT NULL DEFAULT 0,
 host_rate DECIMAL(5,2) NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_bid_origin (
 bid_id BIGINT NOT NULL PRIMARY KEY,room_id BIGINT NOT NULL,host_id BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_fund_order (
 order_id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, room_id BIGINT NULL, host_id BIGINT NULL,
 host_rate DECIMAL(5,2) NOT NULL DEFAULT 0, host_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 KEY idx_shop_order(merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_fund_withdrawal (
 withdrawal_id BIGINT NOT NULL PRIMARY KEY,merchant_id BIGINT NOT NULL,amount DECIMAL(14,2) NOT NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'frozen', KEY idx_shop_withdraw(merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_bond (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,merchant_id BIGINT NOT NULL,payer_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL, paid_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 refunded_at DATETIME NULL, KEY idx_shop_bond(merchant_id,refunded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_closure (
 merchant_id BIGINT NOT NULL PRIMARY KEY,requested_at DATETIME NOT NULL,refund_at DATETIME NOT NULL,
 closed_at DATETIME NULL,KEY idx_due(closed_at,refund_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO auc_app_config(config_key,config_value,value_type,description)
 VALUES('shop.bond_amount','0','number','店铺保证金（元，0至999999）');
