SET NAMES utf8mb4;
-- AI 问答（原 AI 客服）第一批的运营后台菜单：客服知识库、AI 客服设置。可重复执行，只插不改。
-- 与“在线客服”(16110) 同级，挂在“拍卖商城”(16000) 下；16110 是 'C' 类页面菜单，不能再挂子页面。
-- order_num 与在线客服同为 10，menu_id 16111/16112 紧跟 16110，侧栏里排在在线客服后面、艺术展览(11)前面。
-- 前置：sql/20260910_platform_shop_support.sql（在线客服菜单）；页面数据依赖 sql/20260918_support_ai.sql。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN (16111,16112); DELETE FROM sys_menu WHERE menu_id IN (16111,16112);
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,query,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time,update_by,update_time,remark)
SELECT 16111,'AI 问答知识库',16000,10,'support-knowledge','auction/support/knowledge','','',1,0,'C','0','0','auction:manage','question','admin',NOW(),'',NULL,'AI 问答引用的问答库：录入、发布停用、试搜'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id=16111);
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,query,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time,update_by,update_time,remark)
SELECT 16112,'AI 问答设置',16000,10,'support-ai','auction/support/ai-settings','','',1,0,'C','0','0','auction:manage','tool','admin',NOW(),'',NULL,'AI 问答总开关、欢迎语、转人工关键词与近 7 天用量'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id=16112);
-- 已经能看到“在线客服”的角色，一并看到这两个菜单；超级管理员不走 sys_role_menu，不受影响。
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT rm.role_id,new_menu.menu_id FROM (SELECT DISTINCT role_id FROM sys_role_menu WHERE menu_id=16110) rm
CROSS JOIN (SELECT 16111 AS menu_id UNION ALL SELECT 16112) new_menu
WHERE NOT EXISTS (SELECT 1 FROM sys_role_menu existing WHERE existing.role_id=rm.role_id AND existing.menu_id=new_menu.menu_id);
