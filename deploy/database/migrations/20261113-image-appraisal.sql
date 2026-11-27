-- Separate asynchronous appraisal fulfilment from the five-minute live-call queue.
-- No existing orders, prices or feature switches are changed.
CREATE TABLE IF NOT EXISTS live_image_appraisal (
  entry_id BIGINT NOT NULL PRIMARY KEY,
  expert_user_id BIGINT NOT NULL,
  urgency VARCHAR(12) NOT NULL,
  response_seconds INT NOT NULL,
  deadline_at DATETIME(3) NULL,
  claimed_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_image_appraisal_expert (expert_user_id, entry_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_image_appraisal_voice (
  entry_id BIGINT NOT NULL PRIMARY KEY,
  revision BIGINT NOT NULL DEFAULT 1,
  duration_ms INT NOT NULL DEFAULT 0,
  voice_bytes MEDIUMBLOB NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
