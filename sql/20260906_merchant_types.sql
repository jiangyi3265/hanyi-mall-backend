-- Keep existing operator changes. Edit these JSON option lists in Business settings.
INSERT INTO auc_app_config(config_key,config_value,value_type,description,is_secret)
SELECT 'merchant.types','[{"value":"artist","label":"艺术家"},{"value":"institution","label":"艺术机构"},{"value":"merchant","label":"艺术品商家"},{"value":"collector","label":"个人藏家"}]','json','入驻类型选项：新增value/label，保留已有编码',0
WHERE NOT EXISTS(SELECT 1 FROM auc_app_config WHERE config_key='merchant.types');
INSERT INTO auc_app_config(config_key,config_value,value_type,description,is_secret)
SELECT 'merchant.art_types','[{"value":"painting","label":"国画"},{"value":"oil","label":"油画"},{"value":"porcelain","label":"瓷画"},{"value":"calligraphy","label":"书法"},{"value":"craft","label":"工艺品"},{"value":"other","label":"其他"}]','json','艺术家类型选项：新增value/label，保留已有编码',0
WHERE NOT EXISTS(SELECT 1 FROM auc_app_config WHERE config_key='merchant.art_types');
