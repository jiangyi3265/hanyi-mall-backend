-- Seed once; never overwrite operator settings or historical transaction snapshots.
INSERT INTO auc_app_config (config_key,config_value,value_type,description,is_secret)
SELECT 'business.fees','{"mallCommissionRate":10,"auctionCommissionRate":12,"withdrawalFeeRate":3}',
       'string','商城佣金、拍卖佣金与提现手续费：各自1%～20%，仅向卖家计佣',0
WHERE NOT EXISTS (SELECT 1 FROM auc_app_config WHERE config_key='business.fees');
