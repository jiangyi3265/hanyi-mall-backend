-- Optional shop-owned advertising background and QR layout; existing shops use the default poster.
ALTER TABLE auc_merchant ADD COLUMN poster_config TEXT DEFAULT NULL;
