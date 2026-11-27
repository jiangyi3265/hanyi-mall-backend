-- Additive: no changes to existing orders, deposits or settlement currencies.
CREATE TABLE IF NOT EXISTS live_proxy_bid (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 auction_id BIGINT NOT NULL, user_id BIGINT NOT NULL, maximum DECIMAL(14,2) NOT NULL,
 active TINYINT NOT NULL DEFAULT 1, revision BIGINT NOT NULL DEFAULT 1,
 priority_seq BIGINT NOT NULL DEFAULT 1,
 priority_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 terms_version VARCHAR(100) NOT NULL,
 UNIQUE KEY live_proxy_owner(auction_id,user_id), KEY live_proxy_order(auction_id,active,maximum,priority_seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Private authorization history: never included in public bids or ordinary audit exports.
CREATE TABLE IF NOT EXISTS live_proxy_authorization (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, auction_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 maximum DECIMAL(14,2) NOT NULL, active TINYINT NOT NULL, revision BIGINT NOT NULL,
 priority_seq BIGINT NOT NULL, terms_version VARCHAR(100) NOT NULL,
 authorization_version VARCHAR(24) NOT NULL DEFAULT 'proxy-v1', ip VARCHAR(64) NOT NULL DEFAULT '',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY live_proxy_revision(auction_id,user_id,revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_room_subscription (
 user_id BIGINT NOT NULL, room_id BIGINT NOT NULL, active TINYINT NOT NULL DEFAULT 1,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,room_id), KEY live_room_subscribers(room_id,active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_session_notice (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,user_id BIGINT NOT NULL,room_id BIGINT NOT NULL,
 kind VARCHAR(24) NOT NULL,event_key VARCHAR(100) NOT NULL,title VARCHAR(120) NOT NULL,title_en VARCHAR(160) NOT NULL DEFAULT '',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),read_at DATETIME(3) NULL,
 UNIQUE KEY live_session_notice_once(user_id,room_id,event_key),KEY live_session_inbox(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
