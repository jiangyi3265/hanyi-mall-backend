-- Additive and repeatable. Apply before deploying the matching backend.
CREATE TABLE IF NOT EXISTS live_media_peer (
 room_id BIGINT NOT NULL, rtc_user_id VARCHAR(80) NOT NULL,
 issued_ms BIGINT NOT NULL, room_event_ms BIGINT NOT NULL DEFAULT 0,
 present TINYINT NOT NULL DEFAULT 0, video_event_ms BIGINT NOT NULL DEFAULT 0,
 video_active TINYINT NOT NULL DEFAULT 0,
 PRIMARY KEY(room_id,rtc_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_media_event (
 event_key CHAR(64) PRIMARY KEY, room_id BIGINT NOT NULL, rtc_user_id VARCHAR(80) NOT NULL,
 event_type INT NOT NULL, event_ms BIGINT NOT NULL, accepted TINYINT NOT NULL,
 received_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), KEY idx_media_room(room_id,received_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_call_clock (
 entry_id BIGINT PRIMARY KEY, served_ms BIGINT NOT NULL DEFAULT 0, running_since_ms BIGINT NULL,
 host_seen_ms BIGINT NOT NULL DEFAULT 0, guest_seen_ms BIGINT NOT NULL DEFAULT 0,
 paused_at_ms BIGINT NULL, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Preserve already consumed time; existing calls resume only after new media proof.
INSERT IGNORE INTO live_call_clock(entry_id,served_ms,paused_at_ms)
SELECT id,LEAST(duration_seconds*1000,GREATEST(0,TIMESTAMPDIFF(MICROSECOND,connected_at,COALESCE(ended_at,NOW(3)))/1000)),UNIX_TIMESTAMP(NOW(3))*1000
FROM live_entry WHERE kind IN ('free','paid') AND connected_at IS NOT NULL;
CREATE TABLE IF NOT EXISTS live_appraisal_report (
 entry_id BIGINT PRIMARY KEY, revision BIGINT NOT NULL DEFAULT 0, draft_json LONGTEXT NOT NULL,
 published_version INT NOT NULL DEFAULT 0, updated_by VARCHAR(100) NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_appraisal_report_version (
 entry_id BIGINT NOT NULL, version INT NOT NULL, content_json LONGTEXT NOT NULL,
 published_by VARCHAR(100) NOT NULL, published_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(entry_id,version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_appraisal_image (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, entry_id BIGINT NOT NULL, mime_type VARCHAR(30) NOT NULL,
 image_bytes MEDIUMBLOB NOT NULL, created_by VARCHAR(100) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), KEY idx_report_image(entry_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
