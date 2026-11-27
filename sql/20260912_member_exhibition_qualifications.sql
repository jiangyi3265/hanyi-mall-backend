-- Repeatable migration; preserves existing content, balances and operator settings.
SET @gallery_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_content' AND column_name='gallery_images');
SET @gallery_sql=IF(@gallery_exists=0,'ALTER TABLE auc_content ADD COLUMN gallery_images JSON DEFAULT NULL COMMENT ''展览轮播或资质图片''','SELECT 1');
PREPARE gallery_stmt FROM @gallery_sql;
EXECUTE gallery_stmt;
DEALLOCATE PREPARE gallery_stmt;

INSERT INTO auc_app_config(config_key,config_value,value_type,is_secret,description)
SELECT 'member.levels','[{"published":0,"sold":0},{"published":5,"sold":1},{"published":20,"sold":5},{"published":50,"sold":20},{"published":100,"sold":50}]','json',0,'会员1至5星门槛：发布藏品数与确认收货卖出件数同时满足'
WHERE NOT EXISTS(SELECT 1 FROM auc_app_config WHERE config_key='member.levels');

INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,query,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time,update_by,update_time,remark)
SELECT n.id,n.name,16000,n.sort,n.path,n.component,'','',1,0,'C','0','0','auction:manage',n.icon,'admin',NOW(),'',NULL,''
FROM (SELECT 16120 id,'艺术展览' name,11 sort,'exhibitions' path,'auction/exhibitions/index' component,'date' icon
      UNION ALL SELECT 16130,'平台资质',12,'qualifications','auction/qualifications/index','documentation'
      UNION ALL SELECT 16140,'会员星级',13,'member-levels','auction/member-levels/index','star') n
WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE menu_id=n.id);
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT rm.role_id,n.menu_id FROM (SELECT DISTINCT role_id FROM sys_role_menu WHERE menu_id=16000) rm
CROSS JOIN (SELECT 16120 menu_id UNION ALL SELECT 16130 UNION ALL SELECT 16140) n
WHERE NOT EXISTS(SELECT 1 FROM sys_role_menu x WHERE x.role_id=rm.role_id AND x.menu_id=n.menu_id);
