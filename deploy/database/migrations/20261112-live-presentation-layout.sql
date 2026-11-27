-- Independent table leaves previous presentation/playback records unchanged. Rerunnable.
CREATE TABLE IF NOT EXISTS live_presentation_layout (
  room_id BIGINT NOT NULL PRIMARY KEY,
  layout_json TEXT NOT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
