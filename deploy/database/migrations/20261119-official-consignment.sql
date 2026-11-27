CREATE TABLE IF NOT EXISTS live_room_consignment (
  room_id BIGINT NOT NULL,
  goods_id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  granted_by BIGINT NOT NULL,
  granted_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (room_id,goods_id),
  KEY consignment_goods (goods_id,merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
