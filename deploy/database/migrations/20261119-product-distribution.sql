SET @distribution_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE auc_goods ADD COLUMN distribution_rate DECIMAL(5,2) NULL', 'SELECT 1')
  FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_goods' AND column_name='distribution_rate');
PREPARE distribution_stmt FROM @distribution_ddl;
EXECUTE distribution_stmt;
DEALLOCATE PREPARE distribution_stmt;

SET @distribution_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE live_shop_goods ADD COLUMN market_link TINYINT NOT NULL DEFAULT 0', 'SELECT 1')
  FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='live_shop_goods' AND column_name='market_link');
PREPARE distribution_stmt FROM @distribution_ddl;
EXECUTE distribution_stmt;
DEALLOCATE PREPARE distribution_stmt;

SET @distribution_ddl = (SELECT IF(COUNT(*)=0,
  'ALTER TABLE live_room_auction_link ADD COLUMN market_link TINYINT NOT NULL DEFAULT 0', 'SELECT 1')
  FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='live_room_auction_link' AND column_name='market_link');
PREPARE distribution_stmt FROM @distribution_ddl;
EXECUTE distribution_stmt;
DEALLOCATE PREPARE distribution_stmt;
