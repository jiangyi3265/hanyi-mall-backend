-- Additive and repeatable. Run before installing the backend.
CREATE TABLE IF NOT EXISTS live_shop_goods (
  room_id BIGINT NOT NULL,
  goods_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (room_id, goods_id),
  KEY idx_live_shop_goods (goods_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_shop_order (
  order_id BIGINT NOT NULL PRIMARY KEY,
  room_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_live_shop_order_room (room_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
