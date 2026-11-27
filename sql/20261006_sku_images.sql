-- Existing variants keep using the product cover until a dedicated picture is uploaded.
-- Order items already store cover_image as an immutable purchase-time snapshot.
ALTER TABLE auc_goods_sku ADD COLUMN image VARCHAR(255) DEFAULT NULL AFTER spec_text;
