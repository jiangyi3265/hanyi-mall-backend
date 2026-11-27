-- Configuration only. No credentials, customer data, or enabled defaults.
CREATE TABLE IF NOT EXISTS auc_feature_config (
 id TINYINT NOT NULL PRIMARY KEY,
 revision BIGINT NOT NULL DEFAULT 0,
 payload LONGTEXT NOT NULL,
 updated_by VARCHAR(64) NOT NULL DEFAULT '',
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO auc_feature_config(id,payload) VALUES(1,'{}');
