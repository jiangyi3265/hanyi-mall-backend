-- Additive, repeatable. Existing withdrawal requests keep zero fees and their original payout.
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_withdrawal' AND column_name='fee_rate')=0,
  'ALTER TABLE auc_withdrawal ADD COLUMN fee_rate DECIMAL(5,2) NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_withdrawal' AND column_name='fee_amount')=0,
  'ALTER TABLE auc_withdrawal ADD COLUMN fee_amount DECIMAL(14,2) NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_withdrawal' AND column_name='net_amount')=0,
  'ALTER TABLE auc_withdrawal ADD COLUMN net_amount DECIMAL(14,2) DEFAULT NULL', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
