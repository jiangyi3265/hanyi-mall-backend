SET NAMES utf8mb4;
-- A non-login bookkeeping member owns the platform shop; never bind it to a customer's account.
CREATE TABLE IF NOT EXISTS auc_platform_shop (
  shop_id TINYINT NOT NULL PRIMARY KEY,
  merchant_id BIGINT NOT NULL UNIQUE,
  user_id BIGINT NOT NULL UNIQUE,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT INTO auc_user(phone,password_hash,nickname,status)
SELECT 'platform:official','!platform-account-login-disabled','翰艺拍卖官方店结算账户',0
WHERE NOT EXISTS (SELECT 1 FROM auc_user WHERE phone='platform:official');
INSERT INTO auc_merchant(user_id,merchant_type,name,logo,introduction,status)
SELECT u.user_id,'merchant','翰艺拍卖官方店','https://paimais.oksja.cn/static/assets/hanyi-logo.jpg','平台自营与受托送拍藏品，由翰艺拍卖提供发布、售卖、拍卖及履约服务。','approved'
FROM auc_user u WHERE u.phone='platform:official'
AND NOT EXISTS (SELECT 1 FROM auc_merchant m WHERE m.user_id=u.user_id);
INSERT INTO auc_platform_shop(shop_id,merchant_id,user_id)
SELECT 1,m.merchant_id,m.user_id FROM auc_merchant m JOIN auc_user u ON u.user_id=m.user_id
WHERE u.phone='platform:official' AND NOT EXISTS (SELECT 1 FROM auc_platform_shop WHERE shop_id=1)
ORDER BY m.merchant_id LIMIT 1;

CREATE TABLE IF NOT EXISTS auc_support_thread (
  user_id BIGINT NOT NULL PRIMARY KEY,
  last_message_id BIGINT NOT NULL DEFAULT 0,
  user_read_id BIGINT NOT NULL DEFAULT 0,
  admin_read_id BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auc_support_message (
  message_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  sender_role VARCHAR(10) NOT NULL,
  operator VARCHAR(64) DEFAULT NULL,
  client_key VARCHAR(64) NOT NULL,
  content VARCHAR(2000) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_support_retry(user_id,sender_role,client_key),
  KEY idx_support_user_message(user_id,message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,query,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time,update_by,update_time,remark)
SELECT 16100,'官方店铺',16000,1,'platform-shop','auction/platform-shop/index','','',1,0,'C','0','0','auction:manage','shopping','admin',NOW(),'',NULL,''
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id=16100);
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,query,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time,update_by,update_time,remark)
SELECT 16110,'在线客服',16000,10,'support','auction/support/index','','',1,0,'C','0','0','auction:manage','message','admin',NOW(),'',NULL,''
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id=16110);
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT rm.role_id,new_menu.menu_id FROM (SELECT DISTINCT role_id FROM sys_role_menu WHERE menu_id=16000) rm
CROSS JOIN (SELECT 16100 AS menu_id UNION ALL SELECT 16110) new_menu
WHERE NOT EXISTS (SELECT 1 FROM sys_role_menu existing WHERE existing.role_id=rm.role_id AND existing.menu_id=new_menu.menu_id);
