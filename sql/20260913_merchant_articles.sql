-- Repeatable; existing content and financial records are preserved.
SET @article_version_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='auc_content' AND column_name='submission_version');
SET @article_version_sql=IF(@article_version_exists=0,'ALTER TABLE auc_content ADD COLUMN submission_version INT NOT NULL DEFAULT 0 COMMENT ''商家投稿版本，防止审核旧稿''','SELECT 1');
PREPARE article_version_stmt FROM @article_version_sql;
EXECUTE article_version_stmt;
DEALLOCATE PREPARE article_version_stmt;

INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,query,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time,update_by,update_time,remark)
SELECT 16150,'艺术动态',16000,14,'articles','auction/articles/index','','',1,0,'C','0','0','auction:manage','documentation','admin',NOW(),'',NULL,'商家文章投稿与平台资讯审核'
WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE menu_id=16150);
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT DISTINCT rm.role_id,16150 FROM sys_role_menu rm WHERE rm.menu_id=16000
AND NOT EXISTS(SELECT 1 FROM sys_role_menu existing WHERE existing.role_id=rm.role_id AND existing.menu_id=16150);
