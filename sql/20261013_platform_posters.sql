SET NAMES utf8mb4;
-- The existing official merchant poster_config is reused; home settings are written only on Save.
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,query,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time,remark)
SELECT 16113,'二维码海报',16000,10,'posters','auction/posters/index','','',1,1,'C','0','0','auction:manage','component','admin',NOW(),'首页与官方店铺二维码海报：背景上传、位置与尺寸'
WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE menu_id=16113 OR component='auction/posters/index');
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT DISTINCT rm.role_id,m.menu_id FROM sys_role_menu rm JOIN sys_menu m ON m.component='auction/posters/index'
WHERE rm.menu_id=16100 AND NOT EXISTS(SELECT 1 FROM sys_role_menu existing WHERE existing.role_id=rm.role_id AND existing.menu_id=m.menu_id);
