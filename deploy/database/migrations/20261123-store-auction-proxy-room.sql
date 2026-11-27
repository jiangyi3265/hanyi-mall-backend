-- NULL identifies the existing native live-lot instructions.
SET @proxy_room_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE live_proxy_bid ADD COLUMN source_room_id BIGINT NULL',
  'SELECT 1') FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='live_proxy_bid' AND column_name='source_room_id');
PREPARE proxy_room_stmt FROM @proxy_room_ddl;
EXECUTE proxy_room_stmt;
DEALLOCATE PREPARE proxy_room_stmt;
