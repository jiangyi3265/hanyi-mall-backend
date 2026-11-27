-- Additive migration for existing split-screen installations, run before the JAR.
SET @presentation_sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='live_room_presentation' AND COLUMN_NAME='loop_playback')=0,'ALTER TABLE live_room_presentation ADD COLUMN loop_playback TINYINT NOT NULL DEFAULT 0','SELECT 1');
PREPARE presentation_stmt FROM @presentation_sql;
EXECUTE presentation_stmt;
DEALLOCATE PREPARE presentation_stmt;
SET @presentation_sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='live_room_presentation' AND COLUMN_NAME='duration_ms')=0,'ALTER TABLE live_room_presentation ADD COLUMN duration_ms BIGINT NOT NULL DEFAULT 0','SELECT 1');
PREPARE presentation_stmt FROM @presentation_sql;
EXECUTE presentation_stmt;
DEALLOCATE PREPARE presentation_stmt;
