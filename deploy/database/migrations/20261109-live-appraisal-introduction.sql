-- Private customer text; additive and repeatable. Run before the matching JAR.
CREATE TABLE IF NOT EXISTS live_appraisal_introduction (
 entry_id BIGINT NOT NULL PRIMARY KEY, revision BIGINT NOT NULL DEFAULT 0,
 introduction TEXT NOT NULL, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
