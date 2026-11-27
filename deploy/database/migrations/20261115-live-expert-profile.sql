-- XC-2026-0044 #133. Public expert introduction; no existing room/order data is changed.
CREATE TABLE IF NOT EXISTS live_expert_profile (
  expert_user_id bigint NOT NULL,
  introduction text NOT NULL,
  images text NOT NULL,
  revision int NOT NULL DEFAULT 0,
  updated_at datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (expert_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Expert public introduction, edited by its owner';
