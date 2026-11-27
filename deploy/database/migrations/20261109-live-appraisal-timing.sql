-- Additive and repeatable. Apply before deploying the matching backend.
-- NULL paid_seconds preserves existing package durations until the host sets a default.
CREATE TABLE IF NOT EXISTS live_room_appraisal_timing (
 room_id BIGINT NOT NULL PRIMARY KEY,
 paid_seconds INT NULL,
 revision BIGINT NOT NULL DEFAULT 0,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Keep the purchased duration/product snapshot immutable. This is a separate
-- effective service-time budget, in milliseconds, including time already served.
CREATE TABLE IF NOT EXISTS live_call_time_adjustment (
 entry_id BIGINT NOT NULL PRIMARY KEY,
 limit_ms BIGINT NOT NULL,
 revision BIGINT NOT NULL DEFAULT 0,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
