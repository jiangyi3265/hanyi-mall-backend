-- Additive. Overseas delivery addresses and the platform's single overseas freight. Repeatable; off until an operator sets a fee.
SET @overseas_ddl = (SELECT IF(COUNT(*)=0,'ALTER TABLE auc_address ADD COLUMN country VARCHAR(60) NOT NULL DEFAULT '''' AFTER receiver_phone','SELECT 1') FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_address' AND column_name='country');
PREPARE overseas_stmt FROM @overseas_ddl;
EXECUTE overseas_stmt;
DEALLOCATE PREPARE overseas_stmt;
INSERT INTO auc_app_config(config_key,config_value,value_type,description,is_secret)
SELECT 'delivery.overseas_freight','{"enabled":false,"fee":"0.00"}','json','海外收货统一运费：每张订单收取一次；未启用时不能下单到海外地址',0
WHERE NOT EXISTS (SELECT 1 FROM auc_app_config WHERE config_key='delivery.overseas_freight');
