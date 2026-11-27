-- Legacy variants fall back to the product measurement. Orders keep their existing snapshots.
ALTER TABLE auc_goods_sku ADD COLUMN size_text VARCHAR(80) DEFAULT NULL AFTER spec_text;
