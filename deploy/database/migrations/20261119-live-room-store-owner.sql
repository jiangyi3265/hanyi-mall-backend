CREATE TABLE IF NOT EXISTS live_room_store_owner (
  room_id BIGINT NOT NULL PRIMARY KEY,
  owner_user_id BIGINT NOT NULL,
  KEY idx_room_store_owner (owner_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_room_auction_link (
  room_id BIGINT NOT NULL,
  auction_id BIGINT NOT NULL,
  PRIMARY KEY (room_id,auction_id),
  KEY idx_auction_link (auction_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
