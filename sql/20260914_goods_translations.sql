-- Additive only: original product, order and settlement data are never rewritten.
CREATE TABLE IF NOT EXISTS auc_goods_translation (
  source_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  source_text MEDIUMTEXT NOT NULL,
  translated_text MEDIUMTEXT NULL,
  provider_note TEXT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'pending',
  attempts INT NOT NULL DEFAULT 0,
  retry_at DATETIME NULL,
  lease_token CHAR(36) NULL,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (source_hash),
  KEY idx_translation_queue (status, retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS auc_translation_usage (
  usage_day DATE NOT NULL,
  source_characters INT NOT NULL DEFAULT 0,
  PRIMARY KEY (usage_day)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
