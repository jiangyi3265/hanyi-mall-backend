SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='live_identity_application' AND column_name='evidence_back'), 'SELECT 1', 'ALTER TABLE live_identity_application ADD COLUMN evidence_back LONGBLOB NULL');
PREPARE identity_column FROM @ddl;
EXECUTE identity_column;
DEALLOCATE PREPARE identity_column;
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='live_identity_application' AND column_name='evidence_back_type'), 'SELECT 1', 'ALTER TABLE live_identity_application ADD COLUMN evidence_back_type VARCHAR(32) NULL');
PREPARE identity_column FROM @ddl;
EXECUTE identity_column;
DEALLOCATE PREPARE identity_column;
