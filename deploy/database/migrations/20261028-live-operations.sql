-- Additive operations settings. Repeatable: existing rows and operator choices are never overwritten.
-- Platform defaults for free appraisal (applied to new sessions) and the contribution-ranking switch.
CREATE TABLE IF NOT EXISTS live_global_option (
 id INT NOT NULL PRIMARY KEY, free_daily_limit INT NOT NULL DEFAULT 1, free_seconds INT NOT NULL DEFAULT 60,
 ranking_enabled TINYINT NOT NULL DEFAULT 1, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO live_global_option(id) VALUES(1);
-- Minor protection: sending gifts requires an identity reviewer's confirmation that the holder is 18 or older.
CREATE TABLE IF NOT EXISTS live_age_check (
 user_id BIGINT NOT NULL PRIMARY KEY, adult TINYINT NOT NULL DEFAULT 0, operator VARCHAR(64) NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
