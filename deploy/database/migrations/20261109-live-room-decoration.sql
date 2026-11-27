-- Additive and repeatable. Run before the matching backend; existing rooms use defaults without a row.
CREATE TABLE IF NOT EXISTS live_room_decoration (
 room_id BIGINT NOT NULL PRIMARY KEY,
 background_url VARCHAR(255) NOT NULL DEFAULT '',
 background_x INT NOT NULL DEFAULT 50, background_y INT NOT NULL DEFAULT 50,
 title VARCHAR(80) NOT NULL DEFAULT '', title_en VARCHAR(120) NOT NULL DEFAULT '',
 title_x INT NOT NULL DEFAULT 50, title_y INT NOT NULL DEFAULT 20,
 title_size INT NOT NULL DEFAULT 24, title_color CHAR(7) NOT NULL DEFAULT '#FFFFFF',
 version BIGINT NOT NULL DEFAULT 0, updated_by BIGINT NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
