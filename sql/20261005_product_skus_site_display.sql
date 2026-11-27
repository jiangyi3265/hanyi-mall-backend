-- Run once before starting the new application. Existing goods/cart/orders remain single specification.
ALTER TABLE auc_goods ADD COLUMN has_skus TINYINT NOT NULL DEFAULT 0;
CREATE TABLE IF NOT EXISTS auc_goods_sku (
  sku_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  goods_id BIGINT NOT NULL,
  spec_text VARCHAR(120) NOT NULL,
  price DECIMAL(14,2) NOT NULL,
  stock INT NOT NULL DEFAULT 0,
  active TINYINT NOT NULL DEFAULT 1,
  sort_no INT NOT NULL DEFAULT 0,
  KEY idx_sku_goods (goods_id, active, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
ALTER TABLE auc_cart ADD COLUMN sku_id BIGINT NOT NULL DEFAULT 0,
  DROP INDEX uk_auc_cart_user_goods,
  ADD UNIQUE KEY uk_auc_cart_user_goods_sku (user_id, goods_id, sku_id);
ALTER TABLE auc_order_item ADD COLUMN sku_id BIGINT NOT NULL DEFAULT 0,
  ADD COLUMN spec_text VARCHAR(120) DEFAULT NULL;
INSERT INTO auc_app_config (config_key, config_value, value_type, description, is_secret)
VALUES ('site.display', '{}', 'json', '网站名称与栏目：网站名称、副标题、首页入口、底部导航和页面标题', 0)
ON DUPLICATE KEY UPDATE config_key=VALUES(config_key);
