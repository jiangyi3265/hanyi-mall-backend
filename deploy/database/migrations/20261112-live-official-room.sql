-- Apply before the backend. No merchant ownership or existing room is reassigned.
CREATE TABLE IF NOT EXISTS live_official_room (
  room_id BIGINT NOT NULL PRIMARY KEY,
  merchant_id BIGINT NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_official_merchant (merchant_id,room_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
