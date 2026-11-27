CREATE TABLE IF NOT EXISTS live_plaza_hidden (
  room_id BIGINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_expert_booking_settings (
  expert_id BIGINT NOT NULL PRIMARY KEY,
  paused TINYINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_expert_slot (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  expert_id BIGINT NOT NULL,
  room_id BIGINT NOT NULL,
  start_ms BIGINT NOT NULL,
  end_ms BIGINT NOT NULL,
  capacity INT NOT NULL,
  UNIQUE KEY uq_expert_slot (expert_id,start_ms),
  KEY ix_room_slot (room_id,expert_id,start_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_expert_booking (
  slot_id BIGINT NOT NULL,
  viewer_id BIGINT NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(slot_id,viewer_id),
  CONSTRAINT fk_expert_booking_slot FOREIGN KEY(slot_id) REFERENCES live_expert_slot(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
