-- Additive, repeat-safe upgrade after 20261026-live.sql. Existing orders are not changed.
CREATE TABLE IF NOT EXISTS live_schedule (
 room_id BIGINT NOT NULL PRIMARY KEY, planned_at DATETIME(3) NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_lot_detail (
 auction_id BIGINT NOT NULL PRIMARY KEY, planned_at DATETIME(3) NULL,
 title_en VARCHAR(160) NOT NULL DEFAULT '', description_en TEXT NULL,
 duration_seconds INT NOT NULL DEFAULT 120
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_reservation (
 user_id BIGINT NOT NULL, auction_id BIGINT NOT NULL, active TINYINT NOT NULL DEFAULT 1,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,auction_id), KEY live_reserved_lot(auction_id,active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_notice (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL,
 auction_id BIGINT NOT NULL, room_id BIGINT NOT NULL, kind VARCHAR(24) NOT NULL,
 event_key VARCHAR(80) NOT NULL, title VARCHAR(255) NOT NULL, title_en VARCHAR(255) NOT NULL DEFAULT '',
 read_at DATETIME(3) NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY live_notice_once(user_id,auction_id,event_key), KEY live_notice_user(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_product_extra (
 product_id BIGINT NOT NULL PRIMARY KEY, archived TINYINT NOT NULL DEFAULT 0,
 animation_url VARCHAR(255) NOT NULL DEFAULT ''
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
