-- Private appraisal material only. Additive, repeatable; run before the matching JAR.
-- Originals never enter the public /profile upload tree.
CREATE TABLE IF NOT EXISTS live_appraisal_detail_image (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, entry_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 mime_type VARCHAR(30) NOT NULL, byte_size INT NOT NULL, width INT NOT NULL, height INT NOT NULL, sha256 CHAR(64) NOT NULL,
 image_bytes MEDIUMBLOB NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_appraisal_detail_entry(entry_id,id), UNIQUE KEY uk_appraisal_detail_content(entry_id,sha256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_appraisal_document (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, entry_id BIGINT NOT NULL, filename VARCHAR(160) NOT NULL,
 byte_size INT NOT NULL, document_text MEDIUMTEXT NOT NULL, document_bytes MEDIUMBLOB NOT NULL, sha256 CHAR(64) NOT NULL,
 created_by VARCHAR(100) NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_appraisal_document_entry(entry_id,id), UNIQUE KEY uk_appraisal_document_content(entry_id,sha256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
