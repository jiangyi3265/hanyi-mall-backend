-- Public teaching media is separate from private appraisal materials.
CREATE TABLE IF NOT EXISTS live_presentation_asset (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  room_id BIGINT NOT NULL,
  media_url VARCHAR(255) NOT NULL,
  media_type VARCHAR(12) NOT NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_presentation_asset_room (room_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_room_presentation (
  room_id BIGINT NOT NULL PRIMARY KEY,
  asset_id BIGINT NULL,
  enabled TINYINT NOT NULL DEFAULT 0,
  placement VARCHAR(12) NOT NULL DEFAULT 'top',
  media_percent INT NOT NULL DEFAULT 50,
  playing TINYINT NOT NULL DEFAULT 0,
  loop_playback TINYINT NOT NULL DEFAULT 0,
  duration_ms BIGINT NOT NULL DEFAULT 0,
  position_ms BIGINT NOT NULL DEFAULT 0,
  playback_at_ms BIGINT NOT NULL DEFAULT 0,
  revision BIGINT NOT NULL DEFAULT 0,
  updated_by BIGINT NOT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
