-- Private encrypted evidence. Never expose this table through generic public CRUD or uploads.
CREATE TABLE IF NOT EXISTS live_identity_application (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL,
 personal_data LONGBLOB NOT NULL, evidence LONGBLOB NOT NULL, evidence_type VARCHAR(32) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'pending', reason VARCHAR(500) NOT NULL DEFAULT '',
 operator VARCHAR(64) NULL, reference VARCHAR(120) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), reviewed_at DATETIME(3) NULL,
 active_user BIGINT GENERATED ALWAYS AS (CASE WHEN status='pending' THEN user_id ELSE NULL END) STORED,
 UNIQUE KEY live_identity_pending(active_user), KEY live_identity_user(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
