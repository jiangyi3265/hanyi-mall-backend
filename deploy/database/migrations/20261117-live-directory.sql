-- #150: display taxonomy and copy; no payment or secret configuration.
CREATE TABLE IF NOT EXISTS live_directory_config (
 id tinyint NOT NULL PRIMARY KEY, revision int NOT NULL DEFAULT 0,
 payload mediumtext NOT NULL, updated_by varchar(64) NOT NULL DEFAULT '',
 updated_at datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO live_directory_config(id,payload) VALUES(1,'{}');
CREATE TABLE IF NOT EXISTS live_room_directory (
 room_id bigint NOT NULL PRIMARY KEY, category_key varchar(40) NOT NULL,
 recommended tinyint NOT NULL DEFAULT 0,
 KEY idx_category(category_key,recommended)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
