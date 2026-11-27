-- Additive, repeatable; apply before the backend. Keeps the host's chosen item per room.
CREATE TABLE IF NOT EXISTS live_shop_featured (
  room_id BIGINT NOT NULL PRIMARY KEY,
  goods_id BIGINT NOT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
