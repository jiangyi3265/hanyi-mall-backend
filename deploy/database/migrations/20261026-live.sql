-- Phase 3: additive migration. Back up first; no existing order/payment data is rewritten.
CREATE TABLE IF NOT EXISTS live_room (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 title VARCHAR(100) NOT NULL, title_en VARCHAR(160) NOT NULL DEFAULT '',
 host_user_id BIGINT NOT NULL, mode VARCHAR(16) NOT NULL DEFAULT 'auction',
 status VARCHAR(16) NOT NULL DEFAULT 'draft', cover VARCHAR(255) NOT NULL DEFAULT '',
 announcement VARCHAR(500) NOT NULL DEFAULT '', announcement_en VARCHAR(700) NOT NULL DEFAULT '',
 free_enabled TINYINT NOT NULL DEFAULT 1, paid_enabled TINYINT NOT NULL DEFAULT 0,
 gifts_enabled TINYINT NOT NULL DEFAULT 0, cohost_enabled TINYINT NOT NULL DEFAULT 0,
 free_daily_limit INT NOT NULL DEFAULT 1, free_seconds INT NOT NULL DEFAULT 60,
 active_auction_id BIGINT NULL, active_entry_id BIGINT NULL,
 started_at DATETIME(3) NULL, ended_at DATETIME(3) NULL,
 version BIGINT NOT NULL DEFAULT 0, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY live_room_status(status,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_product (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, kind VARCHAR(16) NOT NULL,
 name VARCHAR(80) NOT NULL, name_en VARCHAR(120) NOT NULL DEFAULT '',
 price DECIMAL(14,2) NOT NULL, priority INT NOT NULL DEFAULT 0, duration_seconds INT NOT NULL DEFAULT 60,
 image VARCHAR(255) NOT NULL DEFAULT '', effect VARCHAR(20) NOT NULL DEFAULT 'static', effect_seconds INT NOT NULL DEFAULT 3,
 points DECIMAL(14,2) NOT NULL DEFAULT 1, ranked TINYINT NOT NULL DEFAULT 1,
 broadcast TINYINT NOT NULL DEFAULT 0, enabled TINYINT NOT NULL DEFAULT 0, room_id BIGINT NULL,
 benefits VARCHAR(500) NOT NULL DEFAULT '', benefits_en VARCHAR(700) NOT NULL DEFAULT '',
 report_enabled TINYINT NOT NULL DEFAULT 0, sort_order INT NOT NULL DEFAULT 0,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_entry (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, room_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL, product_id BIGINT NULL, product_snapshot JSON NULL,
 order_id BIGINT NULL, request_key VARCHAR(64) NOT NULL, status VARCHAR(24) NOT NULL,
 priority INT NOT NULL DEFAULT 0, pinned TINYINT NOT NULL DEFAULT 0,
 duration_seconds INT NOT NULL, amount DECIMAL(14,2) NOT NULL DEFAULT 0, points DECIMAL(14,2) NOT NULL DEFAULT 0,
 ranked TINYINT NOT NULL DEFAULT 1, report_enabled TINYINT NOT NULL DEFAULT 0,
 report TEXT NULL, report_en TEXT NULL, report_by VARCHAR(64) NULL,
 paid_at DATETIME(3) NULL, refund_due DATETIME(3) NULL, invited_at DATETIME(3) NULL,
 guest_ready TINYINT NOT NULL DEFAULT 0, host_ready TINYINT NOT NULL DEFAULT 0, host_muted TINYINT NOT NULL DEFAULT 0,
 connected_at DATETIME(3) NULL, ended_at DATETIME(3) NULL,
 active_user_id BIGINT GENERATED ALWAYS AS (CASE WHEN status IN ('pending_payment','waiting','invited','connected') AND kind <> 'gift' THEN user_id ELSE NULL END) STORED,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY live_request(user_id,request_key), UNIQUE KEY live_order(order_id),
 UNIQUE KEY live_active_user(room_id,active_user_id), KEY live_queue(room_id,status,pinned,priority,created_at),
 KEY live_timeout(status,refund_due), KEY live_user(user_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_restriction (
 room_id BIGINT NOT NULL DEFAULT 0, user_id BIGINT NOT NULL,
 blocked TINYINT NOT NULL DEFAULT 0, muted TINYINT NOT NULL DEFAULT 0, cohost_banned TINYINT NOT NULL DEFAULT 0,
 reason VARCHAR(255) NOT NULL, operator VARCHAR(64) NOT NULL, PRIMARY KEY(room_id,user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_verification (
 user_id BIGINT NOT NULL PRIMARY KEY, status VARCHAR(16) NOT NULL DEFAULT 'pending',
 reference VARCHAR(120) NOT NULL, operator VARCHAR(64) NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_event (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, room_id BIGINT NOT NULL, kind VARCHAR(16) NOT NULL,
 payload JSON NOT NULL, user_id BIGINT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY live_events(room_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_audit (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, room_id BIGINT NOT NULL, actor VARCHAR(64) NOT NULL,
 action VARCHAR(40) NOT NULL, subject_id BIGINT NULL, detail JSON NOT NULL, ip VARCHAR(64) NOT NULL DEFAULT '',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), KEY live_audit_room(room_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_lot (
 auction_id BIGINT NOT NULL PRIMARY KEY, room_id BIGINT NOT NULL, sort_order INT NOT NULL DEFAULT 0,
 paused_seconds INT NULL, KEY live_lot_room(room_id,sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_refund (
 entry_id BIGINT NOT NULL PRIMARY KEY, order_id BIGINT NOT NULL UNIQUE,
 payment_no VARCHAR(40) NOT NULL, channel VARCHAR(20) NOT NULL, amount DECIMAL(14,2) NOT NULL,
 request_no VARCHAR(20) NOT NULL UNIQUE, status VARCHAR(20) NOT NULL DEFAULT 'pending',
 reason VARCHAR(255) NOT NULL, last_error VARCHAR(255) NULL, attempts INT NOT NULL DEFAULT 0,
 lease_until DATETIME(3) NULL, next_attempt DATETIME(3) NULL, completed_at DATETIME(3) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_keyword (
 word VARCHAR(50) NOT NULL PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_media_revoke (
 room_id BIGINT NOT NULL, rtc_user_id VARCHAR(40) NOT NULL, until_at DATETIME(3) NOT NULL,
 next_attempt DATETIME(3) NULL, PRIMARY KEY(room_id,rtc_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_relist (
 auction_id BIGINT NOT NULL PRIMARY KEY, order_id BIGINT NOT NULL UNIQUE,
 new_auction_id BIGINT NULL, new_room_id BIGINT NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'pending', created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- New permission is intentionally NOT granted to merchant-only roles.
CREATE TABLE IF NOT EXISTS live_settings (
 id INT NOT NULL PRIMARY KEY, free_enabled TINYINT NOT NULL DEFAULT 1,
 paid_enabled TINYINT NOT NULL DEFAULT 1, gifts_enabled TINYINT NOT NULL DEFAULT 1,
 cohost_enabled TINYINT NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO live_settings(id) VALUES(1);

-- Editable templates, disabled until operations confirms price, rights and artwork.
-- Insert only on a fresh empty catalogue; never overwrite operational prices.
INSERT INTO live_product(kind,name,name_en,price,priority,duration_seconds,effect,effect_seconds,points,ranked,broadcast,enabled,benefits,benefits_en,report_enabled,sort_order)
SELECT * FROM (
 SELECT 'tier' kind,'快速鉴宝' name,'Quick appraisal' name_en,19.90 price,1 priority,60 duration_seconds,'static' effect,3 effect_seconds,20 points,1 ranked,0 broadcast,0 enabled,'单件藏品口头点评，60秒' benefits,'Verbal comments on one item, 60 seconds' benefits_en,0 report_enabled,1 sort_order
 UNION ALL SELECT 'tier','专业细鉴','Detailed appraisal',59,2,120,'static',3,60,1,0,0,'细节和年代参考，120秒','Detailed comments and estimated period, 120 seconds',0,2
 UNION ALL SELECT 'tier','专家深度鉴宝','Expert appraisal',168,3,300,'static',3,180,1,0,0,'多件藏品交流及电子说明，默认300秒，可由运营修改','Multiple items and written notes; default 300 seconds, editable by operations',1,3
 UNION ALL SELECT 'gift','L1 心意','L1 Appreciation',1,1,60,'static',3,1,1,0,0,'基础礼物','Basic gift',0,11
 UNION ALL SELECT 'gift','L2 喝彩','L2 Cheers',9.9,2,60,'float',3,12,1,0,0,'浮动展示','Floating effect',0,12
 UNION ALL SELECT 'gift','L3 赞赏','L3 Applause',39,3,60,'fullscreen',3,50,1,0,0,'全屏展示','Full-screen effect',0,13
 UNION ALL SELECT 'gift','L4 致敬','L4 Tribute',168,4,60,'banner',5,240,1,0,0,'本场横幅展示','Room banner',0,14
 UNION ALL SELECT 'gift','L5 璀璨','L5 Brilliance',520,5,60,'fullscreen',8,900,1,1,0,'直播间广播及全屏展示','Broadcast across live rooms with full-screen effect',0,15
 UNION ALL SELECT 'gift','L6 皇冠','L6 Crown',1314,6,60,'banner',12,2600,1,1,0,'直播间广播及置顶横幅','Broadcast across live rooms with a pinned banner',0,16
) templates WHERE NOT EXISTS (SELECT 1 FROM live_product);
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,component,is_frame,is_cache,menu_type,visible,status,perms,icon)
SELECT '直播与鉴宝',16000,14,'live','auction/live/index',1,1,'C','0','0','auction:live:manage','video'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='auction:live:manage');
