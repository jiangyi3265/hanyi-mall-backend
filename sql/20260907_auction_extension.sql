-- Additive and repeatable. Existing deadlines become the immutable 30-minute-cap baseline.
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_auction' AND column_name='original_end_time')=0,
  'ALTER TABLE auc_auction ADD COLUMN original_end_time DATETIME NULL COMMENT ''Original deadline; never extended''', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_auction' AND column_name='extension_count')=0,
  'ALTER TABLE auc_auction ADD COLUMN extension_count INT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;
UPDATE auc_auction SET original_end_time=end_time WHERE original_end_time IS NULL;
