-- Existing labels and order snapshots are deliberately preserved.
INSERT INTO auc_app_config (config_key,config_value,value_type,description,is_secret)
VALUES ('goods.varieties','[{"name":"国画","enabled":true,"sortNo":0},{"name":"油画","enabled":true,"sortNo":1},{"name":"书法","enabled":true,"sortNo":2},{"name":"版画","enabled":true,"sortNo":3},{"name":"雕塑","enabled":true,"sortNo":4},{"name":"陶瓷","enabled":true,"sortNo":5},{"name":"工艺品","enabled":true,"sortNo":6},{"name":"杂项类","enabled":true,"sortNo":7}]','json','品种管理：发布商品可选的品种，支持新增、改名、排序和停用',0)
ON DUPLICATE KEY UPDATE config_key=VALUES(config_key);
