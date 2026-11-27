-- Private video is separate from legacy audio. Existing attachments remain readable.
CREATE TABLE IF NOT EXISTS live_image_appraisal_video (
  entry_id BIGINT NOT NULL PRIMARY KEY,
  revision BIGINT NOT NULL DEFAULT 1,
  duration_ms INT NOT NULL DEFAULT 0,
  video_bytes LONGBLOB NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
