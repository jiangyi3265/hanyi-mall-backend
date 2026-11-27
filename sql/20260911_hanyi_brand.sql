-- User-authorized platform rebrand. Preserve merchant banners and all trading records.
SET @brand_needs_update = NOT EXISTS (
  SELECT 1 FROM auc_app_config WHERE config_key='platform.name' AND config_value='翰艺拍卖'
);
UPDATE auc_merchant m JOIN auc_platform_shop p ON p.merchant_id=m.merchant_id AND p.shop_id=1
SET m.name='翰艺拍卖官方店',
    m.logo='https://paimais.oksja.cn/static/assets/hanyi-logo.jpg',
    m.introduction=REPLACE(m.introduction,'砚之雅集','翰艺拍卖')
WHERE @brand_needs_update=1;
INSERT IGNORE INTO auc_app_config(config_key,config_value,value_type,description,is_secret)
VALUES('platform.name','翰艺拍卖','string','平台名称',0);
UPDATE auc_app_config SET config_value='翰艺拍卖',updated_by='brand-release'
WHERE config_key='platform.name' AND config_value<>'翰艺拍卖';
