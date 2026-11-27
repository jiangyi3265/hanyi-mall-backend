-- One public room event per accepted bid. Existing chat/gift events keep a null bid_id.
SET @live_bid_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE live_event ADD COLUMN bid_id BIGINT NULL COMMENT ''Accepted auction bid event identity''',
  'SELECT 1') FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='live_event' AND column_name='bid_id');
PREPARE live_bid_stmt FROM @live_bid_ddl;
EXECUTE live_bid_stmt;
DEALLOCATE PREPARE live_bid_stmt;

SET @live_bid_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE live_event ADD UNIQUE KEY uk_live_event_bid (room_id,bid_id)',
  'SELECT 1') FROM information_schema.statistics
  WHERE table_schema=DATABASE() AND table_name='live_event' AND index_name='uk_live_event_bid');
PREPARE live_bid_stmt FROM @live_bid_ddl;
EXECUTE live_bid_stmt;
DEALLOCATE PREPARE live_bid_stmt;
