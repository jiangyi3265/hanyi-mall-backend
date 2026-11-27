-- Prepaid gifts: purchase is a liability, recipient income is recognized only on send.
CREATE TABLE IF NOT EXISTS live_gift_bag_account (
 user_id BIGINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_gift_bag_action (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 request_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 kind VARCHAR(16) NOT NULL,
 request_json MEDIUMTEXT NOT NULL,
 result_json MEDIUMTEXT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_gift_bag_request(user_id,request_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_gift_bag_lot (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 order_id BIGINT NOT NULL,
 product_id BIGINT NOT NULL,
 room_id BIGINT NULL,
 product_snapshot MEDIUMTEXT NOT NULL,
 unit_price DECIMAL(12,2) NOT NULL,
 quantity INT NOT NULL,
 remaining INT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_gift_bag_lot(order_id,product_id),
 KEY idx_gift_bag_stock(user_id,product_id,remaining,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_gift_bag_delivery (
 entry_id BIGINT NOT NULL PRIMARY KEY,
 lot_id BIGINT NOT NULL,
 action_id BIGINT NOT NULL,
 KEY idx_gift_bag_delivery(lot_id),
 KEY idx_gift_bag_action(action_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
