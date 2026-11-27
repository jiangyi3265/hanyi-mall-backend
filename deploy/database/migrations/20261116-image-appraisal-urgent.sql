-- #142. Preserve existing service availability until the assigned expert pauses it.
CREATE TABLE IF NOT EXISTS live_image_appraisal_settings (
  room_id bigint NOT NULL,
  urgent_accepting tinyint(1) NOT NULL DEFAULT 1,
  revision int NOT NULL DEFAULT 0,
  updated_by varchar(100) NOT NULL DEFAULT '',
  updated_at datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (room_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Per-room urgent image appraisal availability';
