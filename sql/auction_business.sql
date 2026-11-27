-- 翰艺拍卖拍卖商城业务库
-- 非破坏性初始化脚本：仅创建 auc_ 前缀对象，可安全用于包含其他业务表的若依数据库。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS auc_password_reset_audit (
  audit_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  request_id BIGINT DEFAULT NULL,
  operator VARCHAR(64) NOT NULL,
  reason VARCHAR(255) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (audit_id),
  UNIQUE KEY uk_password_reset_request (request_id),
  KEY idx_password_reset_user (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='密码重置审计，不保存密码';

CREATE TABLE IF NOT EXISTS auc_user (
  user_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '会员ID',
  phone VARCHAR(20) NOT NULL COMMENT '手机号',
  password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt密码',
  password_change_required TINYINT NOT NULL DEFAULT 0 COMMENT '客服重置后强制改密',
  temporary_password_expires_at DATETIME DEFAULT NULL,
  nickname VARCHAR(50) NOT NULL COMMENT '昵称',
  avatar VARCHAR(255) DEFAULT '66681343b565b.png' COMMENT '头像',
  real_name VARCHAR(50) DEFAULT NULL COMMENT '真实姓名',
  gender TINYINT NOT NULL DEFAULT 0 COMMENT '0未知 1男 2女',
  profile_intro VARCHAR(200) DEFAULT NULL COMMENT '个人简介',
  inviter_id BIGINT DEFAULT NULL COMMENT '邀请人',
  balance DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT '可用余额',
  frozen_balance DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT '冻结余额',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1正常 0停用',
  failed_login_count INT NOT NULL DEFAULT 0,
  locked_until DATETIME DEFAULT NULL,
  last_login_at DATETIME DEFAULT NULL,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (user_id),
  UNIQUE KEY uk_auc_user_phone (phone),
  KEY idx_auc_user_inviter (inviter_id),
  KEY idx_auc_user_status_created (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商城会员';

CREATE TABLE IF NOT EXISTS auc_user_token (
  token_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  token_hash CHAR(64) NOT NULL COMMENT 'SHA-256，仅保存摘要',
  device VARCHAR(40) NOT NULL DEFAULT 'web',
  expires_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (token_id),
  UNIQUE KEY uk_auc_token_hash (token_hash),
  KEY idx_auc_token_user_expire (user_id, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会员会话';

CREATE TABLE IF NOT EXISTS auc_address (
  address_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  receiver_name VARCHAR(50) NOT NULL,
  receiver_phone VARCHAR(20) NOT NULL,
  province VARCHAR(50) NOT NULL,
  city VARCHAR(50) NOT NULL,
  district VARCHAR(50) NOT NULL,
  detail VARCHAR(255) NOT NULL,
  postal_code VARCHAR(10) DEFAULT NULL,
  is_default TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (address_id),
  KEY idx_auc_address_user (user_id, is_default)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='收货地址';

CREATE TABLE IF NOT EXISTS auc_merchant (
  merchant_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT DEFAULT NULL,
  merchant_type VARCHAR(20) NOT NULL DEFAULT 'institution' COMMENT 'artist/institution/store',
  artist_type VARCHAR(64) DEFAULT NULL,
  name VARCHAR(100) NOT NULL,
  logo VARCHAR(255) DEFAULT NULL,
  cover_image VARCHAR(255) DEFAULT NULL,
  video_url VARCHAR(255) DEFAULT NULL,
  contact_name VARCHAR(50) DEFAULT NULL,
  contact_phone VARCHAR(20) DEFAULT NULL,
  region VARCHAR(100) DEFAULT NULL,
  license_no VARCHAR(100) DEFAULT NULL,
  license_images TEXT,
  introduction TEXT,
  commission_rate DECIMAL(5,2) NOT NULL DEFAULT 10.00,
  status VARCHAR(20) NOT NULL DEFAULT 'pending' COMMENT 'pending/approved/rejected/disabled',
  reject_reason VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (merchant_id),
  KEY idx_auc_merchant_user (user_id),
  KEY idx_auc_merchant_status (status, merchant_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='艺术家与机构入驻';

CREATE TABLE IF NOT EXISTS auc_artist (
  artist_id BIGINT NOT NULL AUTO_INCREMENT,
  merchant_id BIGINT DEFAULT NULL,
  name VARCHAR(80) NOT NULL,
  avatar VARCHAR(255) DEFAULT NULL,
  cover_image VARCHAR(255) DEFAULT NULL,
  artist_type VARCHAR(40) DEFAULT NULL,
  title VARCHAR(100) DEFAULT NULL,
  introduction TEXT,
  video_url VARCHAR(255) DEFAULT NULL,
  follower_count INT NOT NULL DEFAULT 0,
  sold_count INT NOT NULL DEFAULT 0,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (artist_id),
  KEY idx_auc_artist_merchant (merchant_id),
  KEY idx_auc_artist_status (status, artist_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='艺术家资料';

CREATE TABLE IF NOT EXISTS auc_category (
  category_id BIGINT NOT NULL AUTO_INCREMENT,
  parent_id BIGINT NOT NULL DEFAULT 0,
  category_type VARCHAR(30) NOT NULL DEFAULT 'subject' COMMENT 'scene/subject/size/gift/goods',
  name VARCHAR(50) NOT NULL,
  image VARCHAR(255) DEFAULT NULL,
  sort_no INT NOT NULL DEFAULT 0,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (category_id),
  KEY idx_auc_category_type_sort (category_type, status, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商城分类';

CREATE TABLE IF NOT EXISTS auc_goods (
  distribution_rate DECIMAL(5,2) NULL,
  goods_id BIGINT NOT NULL AUTO_INCREMENT,
  merchant_id BIGINT NOT NULL,
  artist_id BIGINT DEFAULT NULL,
  category_id BIGINT DEFAULT NULL,
  title VARCHAR(120) NOT NULL,
  subtitle VARCHAR(255) DEFAULT NULL,
  cover_image VARCHAR(255) NOT NULL,
  images TEXT COMMENT 'JSON图片数组',
  detail_images MEDIUMTEXT NULL COMMENT 'JSON详情图片数组',
  video_url VARCHAR(255) DEFAULT NULL COMMENT '藏品实拍视频，审核后公开',
  description MEDIUMTEXT,
  material VARCHAR(80) DEFAULT NULL,
  size_text VARCHAR(80) DEFAULT NULL,
  weight_grams DECIMAL(12,3) DEFAULT NULL COMMENT '单件重量，克(g)，不含运输包装',
  art_category VARCHAR(32) DEFAULT NULL COMMENT '艺术品品种',
  trade_terms JSON DEFAULT NULL COMMENT '售后和配送规则',
  scene_text VARCHAR(80) DEFAULT NULL,
  subject_text VARCHAR(80) DEFAULT NULL,
  price DECIMAL(14,2) NOT NULL,
  market_price DECIMAL(14,2) DEFAULT NULL,
  storefront_hidden TINYINT NOT NULL DEFAULT 0 COMMENT '店铺展示已删除，交易记录保留',
  stock INT NOT NULL DEFAULT 0,
  sales INT NOT NULL DEFAULT 0,
  goods_type VARCHAR(20) NOT NULL DEFAULT 'normal' COMMENT 'normal/auction',
  status VARCHAR(20) NOT NULL DEFAULT 'draft' COMMENT 'draft/on_sale/off_sale/sold_out',
  audit_status VARCHAR(20) NOT NULL DEFAULT 'pending' COMMENT 'pending/approved/rejected',
  reject_reason VARCHAR(255) DEFAULT NULL,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (goods_id),
  KEY idx_auc_goods_sale (status, audit_status, created_at),
  KEY idx_auc_goods_merchant (merchant_id, status),
  KEY idx_auc_goods_artist (artist_id),
  FULLTEXT KEY ft_auc_goods_title (title, subtitle)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='艺术品商品';

CREATE TABLE IF NOT EXISTS auc_auction (
  auction_id BIGINT NOT NULL AUTO_INCREMENT,
  goods_id BIGINT NOT NULL,
  start_price DECIMAL(14,2) NOT NULL,
  current_price DECIMAL(14,2) NOT NULL,
  bid_increment DECIMAL(14,2) NOT NULL,
  deposit_amount DECIMAL(14,2) NOT NULL,
  deposit_ratio DECIMAL(5,2) DEFAULT NULL,
  rule_snapshot JSON DEFAULT NULL,
  start_time DATETIME NOT NULL,
  end_time DATETIME NOT NULL,
  original_end_time DATETIME DEFAULT NULL COMMENT 'Original auction deadline',
  extension_count INT NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL DEFAULT 'preview' COMMENT 'preview/running/success/failed/cancelled',
  winner_user_id BIGINT DEFAULT NULL,
  bid_count INT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (auction_id),
  UNIQUE KEY uk_auc_auction_goods (goods_id),
  KEY idx_auc_auction_status_time (status, start_time, end_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='竞拍专场';

CREATE TABLE IF NOT EXISTS auc_bid (
  bid_id BIGINT NOT NULL AUTO_INCREMENT,
  auction_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  amount DECIMAL(14,2) NOT NULL,
  bid_no VARCHAR(40) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'leading' COMMENT 'leading/outbid/won/cancelled',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (bid_id),
  UNIQUE KEY uk_auc_bid_no (bid_no),
  KEY idx_auc_bid_auction_time (auction_id, created_at),
  KEY idx_auc_bid_user (user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='出价记录';

CREATE TABLE IF NOT EXISTS auc_deposit (
  deposit_id BIGINT NOT NULL AUTO_INCREMENT,
  auction_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  amount DECIMAL(14,2) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'frozen' COMMENT 'frozen/review/released/applied/deducted/refunded',
  accepted_rules JSON DEFAULT NULL,
  review_reason VARCHAR(500) DEFAULT NULL,
  reviewed_by VARCHAR(64) DEFAULT NULL,
  reviewed_at DATETIME DEFAULT NULL,
  forfeited_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (deposit_id),
  UNIQUE KEY uk_auc_deposit_user (auction_id, user_id),
  KEY idx_auc_deposit_status (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='竞拍保证金';

CREATE TABLE IF NOT EXISTS auc_cart (
  cart_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  goods_id BIGINT NOT NULL,
  quantity INT NOT NULL DEFAULT 1,
  selected TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (cart_id),
  UNIQUE KEY uk_auc_cart_user_goods (user_id, goods_id),
  KEY idx_auc_cart_user (user_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='购物车';

CREATE TABLE IF NOT EXISTS auc_order (
  order_id BIGINT NOT NULL AUTO_INCREMENT,
  order_no VARCHAR(40) NOT NULL,
  user_id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  auction_id BIGINT DEFAULT NULL,
  order_type VARCHAR(20) NOT NULL DEFAULT 'normal' COMMENT 'normal/auction',
  status VARCHAR(20) NOT NULL DEFAULT 'pending_payment' COMMENT 'pending_payment/paid/pending_shipment/shipped/received/completed/cancelled/refunding/refunded',
  goods_amount DECIMAL(14,2) NOT NULL,
  freight_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
  discount_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
  pay_amount DECIMAL(14,2) NOT NULL,
  address_snapshot JSON NOT NULL,
  auction_rules JSON DEFAULT NULL,
  payment_deadline DATETIME DEFAULT NULL,
  buyer_remark VARCHAR(255) DEFAULT NULL,
  paid_at DATETIME DEFAULT NULL,
  shipped_at DATETIME DEFAULT NULL,
  received_at DATETIME DEFAULT NULL,
  completed_at DATETIME DEFAULT NULL,
  cancelled_at DATETIME DEFAULT NULL,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (order_id),
  UNIQUE KEY uk_auc_order_no (order_no),
  KEY idx_auc_order_user_status (user_id, status, created_at),
  KEY idx_auc_order_merchant_status (merchant_id, status, created_at),
  KEY idx_auc_order_auction (auction_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='交易订单';

-- Snapshot new orders only; historical orders require a separate reconciliation.
CREATE TABLE IF NOT EXISTS auc_order_settlement (
  order_id BIGINT NOT NULL,
  order_no VARCHAR(40) NOT NULL,
  merchant_id BIGINT NOT NULL,
  seller_user_id BIGINT NOT NULL,
  order_type VARCHAR(20) NOT NULL,
  gross_amount DECIMAL(14,2) NOT NULL,
  freight_amount DECIMAL(14,2) NOT NULL,
  commission_base DECIMAL(14,2) NOT NULL,
  commission_rate DECIMAL(5,2) NOT NULL,
  commission_amount DECIMAL(14,2) NOT NULL,
  net_amount DECIMAL(14,2) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'pending' COMMENT 'pending/settled/cancelled',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  settled_at DATETIME DEFAULT NULL,
  PRIMARY KEY (order_id),
  KEY idx_settlement_merchant (merchant_id, status, created_at),
  KEY idx_settlement_seller (seller_user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单收货结算快照与佣金账本';

CREATE TABLE IF NOT EXISTS auc_order_item (
  item_id BIGINT NOT NULL AUTO_INCREMENT,
  order_id BIGINT NOT NULL,
  goods_id BIGINT NOT NULL,
  title VARCHAR(120) NOT NULL,
  cover_image VARCHAR(255) NOT NULL,
  price DECIMAL(14,2) NOT NULL,
  quantity INT NOT NULL,
  total_amount DECIMAL(14,2) NOT NULL,
  size_text VARCHAR(80) DEFAULT NULL COMMENT '下单时尺寸快照',
  weight_grams DECIMAL(12,3) DEFAULT NULL COMMENT '下单时单件重量快照，克(g)',
  art_category VARCHAR(32) DEFAULT NULL COMMENT '下单时品种快照',
  goods_version INT DEFAULT NULL COMMENT '下单时商品版本，NULL为历史未留存',
  trade_terms JSON DEFAULT NULL,
  terms_confirmed TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (item_id),
  KEY idx_auc_order_item_order (order_id),
  KEY idx_auc_order_item_goods (goods_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单明细';

CREATE TABLE IF NOT EXISTS auc_payment (
  payment_id BIGINT NOT NULL AUTO_INCREMENT,
  payment_no VARCHAR(40) NOT NULL,
  order_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  channel VARCHAR(20) NOT NULL COMMENT 'balance/wechat/alipay',
  amount DECIMAL(14,2) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'pending' COMMENT 'pending/success/failed/closed/refunded',
  provider_trade_no VARCHAR(100) DEFAULT NULL,
  notify_payload MEDIUMTEXT,
  paid_at DATETIME DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (payment_id),
  UNIQUE KEY uk_auc_payment_no (payment_no),
  KEY idx_auc_payment_order (order_id, status),
  KEY idx_auc_payment_provider (provider_trade_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='支付单';

CREATE TABLE IF NOT EXISTS auc_shipment (
  shipment_id BIGINT NOT NULL AUTO_INCREMENT,
  order_id BIGINT NOT NULL,
  carrier_code VARCHAR(40) NOT NULL,
  carrier_name VARCHAR(80) NOT NULL,
  tracking_no VARCHAR(100) NOT NULL,
  trace_json JSON DEFAULT NULL,
  shipped_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (shipment_id),
  UNIQUE KEY uk_auc_shipment_order (order_id),
  KEY idx_auc_shipment_tracking (tracking_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='物流信息';

CREATE TABLE IF NOT EXISTS auc_review (
  review_id BIGINT NOT NULL AUTO_INCREMENT,
  order_id BIGINT NOT NULL,
  goods_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  score TINYINT NOT NULL,
  content VARCHAR(1000) DEFAULT NULL,
  images TEXT,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (review_id),
  UNIQUE KEY uk_auc_review_order (order_id),
  KEY idx_auc_review_goods (goods_id, status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品评价';

CREATE TABLE IF NOT EXISTS auc_wallet_tx (
  tx_id BIGINT NOT NULL AUTO_INCREMENT,
  tx_no VARCHAR(40) NOT NULL,
  user_id BIGINT NOT NULL,
  tx_type VARCHAR(30) NOT NULL COMMENT 'recharge/payment/refund/deposit/admin_credit/admin_debit/commission/withdrawal',
  direction VARCHAR(10) NOT NULL COMMENT 'income/expense/freeze/unfreeze',
  amount DECIMAL(14,2) NOT NULL,
  balance_after DECIMAL(14,2) NOT NULL,
  related_type VARCHAR(30) DEFAULT NULL,
  related_id BIGINT DEFAULT NULL,
  remark VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (tx_id),
  UNIQUE KEY uk_auc_wallet_tx_no (tx_no),
  KEY idx_auc_wallet_user_time (user_id, created_at),
  KEY idx_auc_wallet_related (related_type, related_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资金流水';

CREATE TABLE IF NOT EXISTS auc_balance_adjustment (
  adjustment_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '余额调整记录ID',
  adjustment_no VARCHAR(40) NOT NULL COMMENT '余额调整单号',
  user_id BIGINT NOT NULL COMMENT '会员ID',
  direction VARCHAR(10) NOT NULL COMMENT 'credit增加/debit扣减',
  amount DECIMAL(14,2) NOT NULL COMMENT '调整金额（正数）',
  balance_before DECIMAL(14,2) NOT NULL COMMENT '调整前可用余额',
  balance_after DECIMAL(14,2) NOT NULL COMMENT '调整后可用余额',
  reason VARCHAR(255) NOT NULL COMMENT '调整原因',
  operator VARCHAR(64) NOT NULL COMMENT '操作管理员',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (adjustment_id),
  UNIQUE KEY uk_auc_balance_adjustment_no (adjustment_no),
  KEY idx_auc_balance_adjustment_user_time (user_id, created_at),
  KEY idx_auc_balance_adjustment_operator_time (operator, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='后台会员余额调整审计';

CREATE TABLE IF NOT EXISTS auc_withdrawal (
  withdrawal_id BIGINT NOT NULL AUTO_INCREMENT,
  withdrawal_no VARCHAR(40) NOT NULL,
  user_id BIGINT NOT NULL,
  amount DECIMAL(14,2) NOT NULL,
  fee_rate DECIMAL(5,2) NOT NULL DEFAULT 0,
  fee_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
  net_amount DECIMAL(14,2) DEFAULT NULL,
  account_name VARCHAR(80) NOT NULL,
  bank_name VARCHAR(100) NOT NULL,
  bank_account_masked VARCHAR(100) NOT NULL,
  bank_account_cipher TEXT NOT NULL COMMENT '生产环境应接KMS加密',
  status VARCHAR(20) NOT NULL DEFAULT 'pending' COMMENT 'pending/approved/paid/rejected',
  reject_reason VARCHAR(255) DEFAULT NULL,
  reviewed_by VARCHAR(64) DEFAULT NULL,
  reviewed_at DATETIME DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (withdrawal_id),
  UNIQUE KEY uk_auc_withdrawal_no (withdrawal_no),
  KEY idx_auc_withdrawal_status (status, created_at),
  KEY idx_auc_withdrawal_user (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='提现申请';

CREATE TABLE IF NOT EXISTS auc_favorite (
  favorite_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  target_type VARCHAR(20) NOT NULL,
  target_id BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (favorite_id),
  UNIQUE KEY uk_auc_favorite (user_id, target_type, target_id),
  KEY idx_auc_favorite_target (target_type, target_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='收藏';

CREATE TABLE IF NOT EXISTS auc_follow (
  follow_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  target_type VARCHAR(20) NOT NULL,
  target_id BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (follow_id),
  UNIQUE KEY uk_auc_follow (user_id, target_type, target_id),
  KEY idx_auc_follow_target (target_type, target_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='关注';

CREATE TABLE IF NOT EXISTS auc_footprint (
  footprint_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  target_type VARCHAR(20) NOT NULL,
  target_id BIGINT NOT NULL,
  viewed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (footprint_id),
  UNIQUE KEY uk_auc_footprint (user_id, target_type, target_id),
  KEY idx_auc_footprint_user_time (user_id, viewed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='浏览足迹';

CREATE TABLE IF NOT EXISTS auc_content (
  content_id BIGINT NOT NULL AUTO_INCREMENT,
  submitter_user_id BIGINT DEFAULT NULL COMMENT '投稿会员',
  submission_version INT NOT NULL DEFAULT 0,
  content_type VARCHAR(30) NOT NULL COMMENT 'article/exhibition/video/banner/notice/qualification',
  related_goods_id BIGINT DEFAULT NULL COMMENT '视频关联商品',
  gallery_images JSON DEFAULT NULL COMMENT '展览轮播或资质图片',
  title VARCHAR(150) NOT NULL,
  cover_image VARCHAR(255) DEFAULT NULL,
  summary VARCHAR(500) DEFAULT NULL,
  content MEDIUMTEXT,
  author VARCHAR(80) DEFAULT NULL,
  video_url VARCHAR(255) DEFAULT NULL,
  location VARCHAR(255) DEFAULT NULL,
  start_time DATETIME DEFAULT NULL,
  end_time DATETIME DEFAULT NULL,
  view_count INT NOT NULL DEFAULT 0,
  sort_no INT NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL DEFAULT 'draft' COMMENT 'draft/pending/published/rejected/offline',
  reject_reason VARCHAR(500) DEFAULT NULL COMMENT '审核驳回原因',
  published_at DATETIME DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (content_id),
  KEY idx_auc_content_type_status (content_type, status, sort_no, published_at),
  KEY idx_auc_content_submitter (submitter_user_id, content_type, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='内容运营';

CREATE TABLE IF NOT EXISTS auc_post (
  post_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  content VARCHAR(2000) NOT NULL,
  images TEXT,
  video_url VARCHAR(255) DEFAULT NULL COMMENT '社区视频地址，审核后公开',
  related_goods_id BIGINT DEFAULT NULL,
  like_count INT NOT NULL DEFAULT 0,
  comment_count INT NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL DEFAULT 'pending' COMMENT 'pending/published/rejected/hidden',
  reject_reason VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (post_id),
  KEY idx_auc_post_status_time (status, created_at),
  KEY idx_auc_post_user (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='发现动态';

CREATE TABLE IF NOT EXISTS auc_comment (
  comment_id BIGINT NOT NULL AUTO_INCREMENT,
  post_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  parent_id BIGINT DEFAULT NULL,
  content VARCHAR(1000) NOT NULL,
  status TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (comment_id),
  KEY idx_auc_comment_post_time (post_id, status, created_at),
  KEY idx_auc_comment_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='动态评论';

CREATE TABLE IF NOT EXISTS auc_post_like (
  like_id BIGINT NOT NULL AUTO_INCREMENT,
  post_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (like_id),
  UNIQUE KEY uk_auc_post_like (post_id, user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='动态点赞';

CREATE TABLE IF NOT EXISTS auc_feedback (
  feedback_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  feedback_type VARCHAR(30) NOT NULL DEFAULT 'suggestion',
  content VARCHAR(2000) NOT NULL,
  images TEXT,
  contact VARCHAR(100) DEFAULT NULL,
  reply VARCHAR(2000) DEFAULT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'pending' COMMENT 'pending/processing/resolved/closed',
  replied_at DATETIME DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (feedback_id),
  KEY idx_auc_feedback_status (status, created_at),
  KEY idx_auc_feedback_user (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='意见反馈';

CREATE TABLE IF NOT EXISTS auc_app_config (
  config_id BIGINT NOT NULL AUTO_INCREMENT,
  config_key VARCHAR(100) NOT NULL,
  config_value MEDIUMTEXT,
  value_type VARCHAR(20) NOT NULL DEFAULT 'string',
  description VARCHAR(255) DEFAULT NULL,
  is_secret TINYINT NOT NULL DEFAULT 0,
  updated_by VARCHAR(64) DEFAULT NULL,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (config_id),
  UNIQUE KEY uk_auc_app_config_key (config_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商城业务配置';

CREATE TABLE IF NOT EXISTS auc_idempotency (
  idempotency_id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  request_key VARCHAR(80) NOT NULL,
  operation VARCHAR(50) NOT NULL,
  result_reference VARCHAR(100) DEFAULT NULL,
  expires_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (idempotency_id),
  UNIQUE KEY uk_auc_idempotency (user_id, operation, request_key),
  KEY idx_auc_idempotency_expire (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='业务幂等键';

INSERT INTO auc_category (category_id, category_type, name, sort_no, status)
VALUES
  (1, 'scene', '客厅装饰', 10, 1), (2, 'scene', '书房雅赏', 20, 1),
  (3, 'scene', '商务馈赠', 30, 1), (4, 'scene', '收藏鉴赏', 40, 1),
  (11, 'subject', '山水', 10, 1), (12, 'subject', '花鸟', 20, 1),
  (13, 'subject', '人物', 30, 1), (14, 'subject', '书法', 40, 1),
  (21, 'size', '斗方', 10, 1), (22, 'size', '四尺', 20, 1),
  (23, 'size', '六尺', 30, 1), (24, 'size', '八尺', 40, 1)
ON DUPLICATE KEY UPDATE name = VALUES(name), status = VALUES(status);

INSERT INTO auc_app_config (config_key, config_value, value_type, description, is_secret)
VALUES
  ('platform.name', '翰艺拍卖', 'string', '平台名称', 0),
  ('auction.trade_rules', '{"enabled":false,"base":"","refundAt":"","paymentHours":"","penaltyPercent":""}', 'string', '新拍卖保证金规则，必须先配置并审核；违约由人工核验', 0),
  ('business.fees', '{"mallCommissionRate":10,"auctionCommissionRate":12,"withdrawalFeeRate":3}', 'string', '商城佣金、拍卖佣金与提现手续费：各自1%～20%，仅向卖家计佣', 0),
  ('customer.service.hours', '09:00-18:00', 'string', '客服在线时间', 0),
  ('order.auto.close.minutes', '30', 'number', '待支付订单自动关闭分钟数', 0),
  ('order.auto.receive.days', '10', 'number', '发货后自动收货天数', 0),
  ('payment.wechat.enabled', 'false', 'boolean', '微信支付开关，配置商户密钥后启用', 0),
  ('payment.alipay.enabled', 'false', 'boolean', '支付宝开关，配置商户密钥后启用', 0),
  ('payment.callback.secret', 'CHANGE_ME_IN_PRODUCTION', 'secret', '支付回调HMAC密钥', 1)
ON DUPLICATE KEY UPDATE description = VALUES(description);

-- 后台菜单。使用独立ID段，避免污染同库中的其他业务菜单。
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, `query`, route_name, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, update_by, update_time, remark)
VALUES
  (16000, '拍卖商城', 0, 1, 'auction', NULL, '', '', 1, 0, 'M', '0', '0', '', 'shopping', 'admin', NOW(), '', NULL, '翰艺拍卖运营后台'),
  (16010, '会员管理', 16000, 1, 'members', 'auction/members/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'user', 'admin', NOW(), '', NULL, ''),
  (16020, '商家与艺术家', 16000, 2, 'merchants', 'auction/merchants/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'peoples', 'admin', NOW(), '', NULL, ''),
  (16030, '作品管理', 16000, 3, 'goods', 'auction/goods/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'shopping', 'admin', NOW(), '', NULL, ''),
  (16040, '竞拍管理', 16000, 4, 'auctions', 'auction/auctions/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'money', 'admin', NOW(), '', NULL, ''),
  (16050, '订单履约', 16000, 5, 'orders', 'auction/orders/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'list', 'admin', NOW(), '', NULL, ''),
  (16060, '资金结算', 16000, 6, 'finance', 'auction/finance/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'money', 'admin', NOW(), '', NULL, ''),
  (16070, '内容运营', 16000, 7, 'content', 'auction/content/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'documentation', 'admin', NOW(), '', NULL, ''),
  (16080, '社区与反馈', 16000, 8, 'community', 'auction/community/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'message', 'admin', NOW(), '', NULL, ''),
  (16090, '业务配置', 16000, 9, 'settings', 'auction/settings/index', '', '', 1, 0, 'C', '0', '0', 'auction:manage', 'edit', 'admin', NOW(), '', NULL, '')
ON DUPLICATE KEY UPDATE menu_name = VALUES(menu_name), parent_id = VALUES(parent_id), path = VALUES(path), component = VALUES(component), perms = VALUES(perms), status = VALUES(status);

INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT 1, menu_id FROM sys_menu WHERE menu_id BETWEEN 16000 AND 16099;

-- Additive and repeatable. Apply before deploying the matching backend.
-- NULL paid_seconds preserves existing package durations until the host sets a default.
CREATE TABLE IF NOT EXISTS live_room_appraisal_timing (
 room_id BIGINT NOT NULL PRIMARY KEY,
 paid_seconds INT NULL,
 revision BIGINT NOT NULL DEFAULT 0,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Keep the purchased duration/product snapshot immutable. This is a separate
-- effective service-time budget, in milliseconds, including time already served.
CREATE TABLE IF NOT EXISTS live_call_time_adjustment (
 entry_id BIGINT NOT NULL PRIMARY KEY,
 limit_ms BIGINT NOT NULL,
 revision BIGINT NOT NULL DEFAULT 0,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Public teaching media is separate from private appraisal materials.
CREATE TABLE IF NOT EXISTS live_presentation_asset (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  room_id BIGINT NOT NULL,
  media_url VARCHAR(255) NOT NULL,
  media_type VARCHAR(12) NOT NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_presentation_asset_room (room_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_room_presentation (
  room_id BIGINT NOT NULL PRIMARY KEY,
  asset_id BIGINT NULL,
  enabled TINYINT NOT NULL DEFAULT 0,
  placement VARCHAR(12) NOT NULL DEFAULT 'top',
  media_percent INT NOT NULL DEFAULT 50,
  playing TINYINT NOT NULL DEFAULT 0,
  loop_playback TINYINT NOT NULL DEFAULT 0,
  duration_ms BIGINT NOT NULL DEFAULT 0,
  position_ms BIGINT NOT NULL DEFAULT 0,
  playback_at_ms BIGINT NOT NULL DEFAULT 0,
  revision BIGINT NOT NULL DEFAULT 0,
  updated_by BIGINT NOT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Private customer text; additive and repeatable. Run before the matching JAR.
CREATE TABLE IF NOT EXISTS live_appraisal_introduction (
 entry_id BIGINT NOT NULL PRIMARY KEY, revision BIGINT NOT NULL DEFAULT 0,
 introduction TEXT NOT NULL, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Additive and repeatable. Run before installing the backend.
CREATE TABLE IF NOT EXISTS live_shop_goods (
  market_link TINYINT NOT NULL DEFAULT 0,
  room_id BIGINT NOT NULL,
  goods_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (room_id, goods_id),
  KEY idx_live_shop_goods (goods_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_shop_order (
  order_id BIGINT NOT NULL PRIMARY KEY,
  room_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_live_shop_order_room (room_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Independent table leaves previous presentation/playback records unchanged. Rerunnable.
CREATE TABLE IF NOT EXISTS live_presentation_layout (
  room_id BIGINT NOT NULL PRIMARY KEY,
  layout_json TEXT NOT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Configuration only. No credentials, customer data, or enabled defaults.
CREATE TABLE IF NOT EXISTS auc_feature_config (
 id TINYINT NOT NULL PRIMARY KEY,
 revision BIGINT NOT NULL DEFAULT 0,
 payload LONGTEXT NOT NULL,
 updated_by VARCHAR(64) NOT NULL DEFAULT '',
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO auc_feature_config(id,payload) VALUES(1,'{}');


-- Apply before the backend. No merchant ownership or existing room is reassigned.
CREATE TABLE IF NOT EXISTS live_official_room (
  room_id BIGINT NOT NULL PRIMARY KEY,
  merchant_id BIGINT NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_official_merchant (merchant_id,room_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Recharge promotions are separate from paid principal. Repeatable, additive migration.
CREATE TABLE IF NOT EXISTS auc_credit_bonus (
 recharge_id BIGINT NOT NULL PRIMARY KEY, amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 remaining_amount DECIMAL(14,2) NOT NULL DEFAULT 0, revoked_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 refund_principal DECIMAL(14,2) NOT NULL DEFAULT 0, config_revision BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_credit_bonus_allocation (
 order_id BIGINT NOT NULL, recharge_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL, returned_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 converted_amount DECIMAL(14,2) NOT NULL DEFAULT 0, converted_returned_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 PRIMARY KEY(order_id,recharge_id), KEY credit_bonus_owner(user_id,order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_credit_bonus_refund (
 refund_id BIGINT NOT NULL PRIMARY KEY, principal_amount DECIMAL(14,2) NOT NULL,
 bonus_reclaimed DECIMAL(14,2) NOT NULL, bonus_deducted DECIMAL(14,2) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Original PayPal currency and stable idempotency identity for each credit refund.
CREATE TABLE IF NOT EXISTS auc_credit_paypal_refund (
 refund_id BIGINT NOT NULL PRIMARY KEY,
 payment_no VARCHAR(40) NOT NULL,
 amount DECIMAL(14,2) NOT NULL,
 currency VARCHAR(3) NOT NULL DEFAULT 'USD',
 request_id VARCHAR(36) NOT NULL,
 provider_refund_id VARCHAR(100) NULL,
 started_at DATETIME NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'pending',
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_credit_pp_request(request_id),
 UNIQUE KEY uk_credit_pp_provider(provider_refund_id),
 KEY idx_credit_pp_payment(payment_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- New live-service orders only. Historical settlements and general wallet balances are unchanged.
CREATE TABLE IF NOT EXISTS live_income_order (
 order_id BIGINT NOT NULL PRIMARY KEY,
 entry_id BIGINT NOT NULL UNIQUE,
 user_id BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL,
 config_revision BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_live_income_user(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_income_account (
 user_id BIGINT NOT NULL PRIMARY KEY,
 available DECIMAL(14,2) NOT NULL DEFAULT 0,
 frozen DECIMAL(14,2) NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_income_withdrawal (
 withdrawal_id BIGINT NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'frozen',
 KEY idx_live_income_withdraw_user(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_income_ledger (
 tx_key VARCHAR(80) NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL,
 balance_after DECIMAL(14,2) NOT NULL,
 remark VARCHAR(255) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_live_income_ledger_user(user_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Private video is separate from legacy audio. Existing attachments remain readable.
CREATE TABLE IF NOT EXISTS live_image_appraisal_video (
  entry_id BIGINT NOT NULL PRIMARY KEY,
  revision BIGINT NOT NULL DEFAULT 1,
  duration_ms INT NOT NULL DEFAULT 0,
  video_bytes LONGBLOB NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- WeChat direct payments are disabled until credentials and merchant domains are configured.
CREATE TABLE IF NOT EXISTS auc_wechat_payment (
 payment_no VARCHAR(32) PRIMARY KEY,
 order_id BIGINT NOT NULL, user_id BIGINT NOT NULL, merchant_id BIGINT NOT NULL,
 active_order_id BIGINT NULL, expected_mchid VARCHAR(32) NOT NULL, expected_appid VARCHAR(32) NOT NULL,
 amount DECIMAL(14,2) NOT NULL, mode VARCHAR(8) NOT NULL, openid VARCHAR(128) NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'pending', provider_trade_no VARCHAR(64) NULL,
 prepay_token TEXT NULL, payable_until DATETIME(3) NOT NULL,
 lease_until DATETIME(3) NULL, last_checked_at DATETIME(3) NULL, last_error VARCHAR(255) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_wechat_active(active_order_id), UNIQUE KEY uk_wechat_trade(provider_trade_no), KEY idx_wechat_due(status,last_checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_wechat_refund (
 request_no VARCHAR(64) PRIMARY KEY, payment_no VARCHAR(32) NOT NULL, amount DECIMAL(14,2) NOT NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'pending', provider_refund_no VARCHAR(64) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 KEY idx_wechat_refund(payment_no,status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_wechat_identity (
 user_id BIGINT NOT NULL, appid VARCHAR(32) NOT NULL, openid VARCHAR(128) NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3), PRIMARY KEY(user_id,appid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_wechat_oauth (
 state_hash CHAR(64) PRIMARY KEY, browser_hash CHAR(64) NOT NULL, token_hash CHAR(64) NOT NULL,
 user_id BIGINT NOT NULL, order_id BIGINT NOT NULL, appid VARCHAR(32) NOT NULL, expires_at DATETIME(3) NOT NULL,
 openid VARCHAR(128) NULL, used TINYINT NOT NULL DEFAULT 0, KEY idx_wechat_oauth_expiry(expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- XC-2026-0044 #133. Public expert introduction; no existing room/order data is changed.
CREATE TABLE IF NOT EXISTS live_expert_profile (
  expert_user_id bigint NOT NULL,
  introduction text NOT NULL,
  images text NOT NULL,
  revision int NOT NULL DEFAULT 0,
  updated_at datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (expert_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Expert public introduction, edited by its owner';

-- #150: display taxonomy and copy; no payment or secret configuration.
CREATE TABLE IF NOT EXISTS live_directory_config (
 id tinyint NOT NULL PRIMARY KEY, revision int NOT NULL DEFAULT 0,
 payload mediumtext NOT NULL, updated_by varchar(64) NOT NULL DEFAULT '',
 updated_at datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO live_directory_config(id,payload) VALUES(1,'{}');
CREATE TABLE IF NOT EXISTS live_expert_directory_hidden (
 room_id bigint NOT NULL PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS live_room_directory (
 room_id bigint NOT NULL PRIMARY KEY, category_key varchar(40) NOT NULL,
 recommended tinyint NOT NULL DEFAULT 0,
 KEY idx_category(category_key,recommended)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_room_store_owner (
  room_id BIGINT NOT NULL PRIMARY KEY,
  owner_user_id BIGINT NOT NULL,
  KEY idx_room_store_owner (owner_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_room_auction_link (
  market_link TINYINT NOT NULL DEFAULT 0,
  room_id BIGINT NOT NULL,
  auction_id BIGINT NOT NULL,
  PRIMARY KEY (room_id,auction_id),
  KEY idx_auction_link (auction_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS auc_shop_funds (
 merchant_id BIGINT NOT NULL PRIMARY KEY,
 available DECIMAL(14,2) NOT NULL DEFAULT 0, frozen DECIMAL(14,2) NOT NULL DEFAULT 0,
 host_rate DECIMAL(5,2) NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_bid_origin (
 bid_id BIGINT NOT NULL PRIMARY KEY,room_id BIGINT NOT NULL,host_id BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_fund_order (
 order_id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, room_id BIGINT NULL, host_id BIGINT NULL,
 host_rate DECIMAL(5,2) NOT NULL DEFAULT 0, host_amount DECIMAL(14,2) NOT NULL DEFAULT 0,
 KEY idx_shop_order(merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_fund_withdrawal (
 withdrawal_id BIGINT NOT NULL PRIMARY KEY,merchant_id BIGINT NOT NULL,amount DECIMAL(14,2) NOT NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'frozen', KEY idx_shop_withdraw(merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_bond (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,merchant_id BIGINT NOT NULL,payer_id BIGINT NOT NULL,
 amount DECIMAL(14,2) NOT NULL, paid_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 refunded_at DATETIME NULL, KEY idx_shop_bond(merchant_id,refunded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_shop_closure (
 merchant_id BIGINT NOT NULL PRIMARY KEY,requested_at DATETIME NOT NULL,refund_at DATETIME NOT NULL,
 closed_at DATETIME NULL,KEY idx_due(closed_at,refund_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO auc_app_config(config_key,config_value,value_type,description)
 VALUES('shop.bond_amount','0','number','店铺保证金（元，0至999999）');

CREATE TABLE IF NOT EXISTS live_room_consignment (
  room_id BIGINT NOT NULL,
  goods_id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  granted_by BIGINT NOT NULL,
  granted_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (room_id,goods_id),
  KEY consignment_goods (goods_id,merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_plaza_hidden (
  room_id BIGINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_expert_booking_settings (
  expert_id BIGINT NOT NULL PRIMARY KEY,
  paused TINYINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_expert_slot (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  expert_id BIGINT NOT NULL,
  room_id BIGINT NOT NULL,
  start_ms BIGINT NOT NULL,
  end_ms BIGINT NOT NULL,
  capacity INT NOT NULL,
  UNIQUE KEY uq_expert_slot (expert_id,start_ms),
  KEY ix_room_slot (room_id,expert_id,start_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS live_expert_booking (
  slot_id BIGINT NOT NULL,
  viewer_id BIGINT NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY(slot_id,viewer_id),
  CONSTRAINT fk_expert_booking_slot FOREIGN KEY(slot_id) REFERENCES live_expert_slot(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
