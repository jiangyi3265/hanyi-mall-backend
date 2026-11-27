-- AI + 人工混合客服的数据层地基。附加式、可重复执行：只加列、加表、加索引，不改写任何一条既有消息。
-- 前置：先执行 sql/20260910_platform_shop_support.sql 建 auc_support_thread / auc_support_message。
-- 执行本文件之后，客服行为不变：AI 由 auction.support.ai.enabled（配置文件）与 auc_support_ai_config.enabled（运营开关）双闸控制，两者都默认关。
-- 回滚只需回滚 JAR：新增列全部带 DEFAULT，旧代码不读它们；四张新表旧代码也不碰。
--
-- 全文检索前置（auc_support_knowledge）：
--   1) MySQL 8.0 的 ngram 分词器是内置插件，不需要安装，直接 WITH PARSER ngram 即可；
--   2) 默认 ngram_token_size=2，即检索词至少 2 个字符才可能有全文命中，单字提问只能走服务层的 LIKE 兜底；
--      上线前确认：SHOW VARIABLES LIKE 'ngram_token_size';
--   3) 如果线上把 ngram_token_size 改过（只能在 my.cnf 里改，改完要重启），必须重建下面两个 FULLTEXT 索引，
--      否则旧索引里的分词长度和查询期分词长度对不上，命中结果不可预期。
SET NAMES utf8mb4;

-- 1) auc_support_thread：本次咨询的状态机。state 只有三态，state_version 是 AI 写回前的乐观锁，
--    session_start_id 是"本次咨询"的起点（老表是一条长期会话，没有边界，"连续两轮""新咨询恢复 AI"都要靠它）。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_thread' AND column_name='state')=0,
  'ALTER TABLE auc_support_thread ADD COLUMN state VARCHAR(16) NOT NULL DEFAULT ''ai'' COMMENT ''ai=AI接待/waiting=待人工/human=人工处理中''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_thread' AND column_name='state_version')=0,
  'ALTER TABLE auc_support_thread ADD COLUMN state_version INT NOT NULL DEFAULT 0 COMMENT ''状态版本号，人工接管即加一，作废在途 AI 回复''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_thread' AND column_name='session_start_id')=0,
  'ALTER TABLE auc_support_thread ADD COLUMN session_start_id BIGINT NOT NULL DEFAULT 0 COMMENT ''本次咨询起点消息号''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_thread' AND column_name='handoff_reason')=0,
  'ALTER TABLE auc_support_thread ADD COLUMN handoff_reason VARCHAR(64) DEFAULT NULL COMMENT ''转人工原因，后台按原因分队列''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_thread' AND column_name='assignee')=0,
  'ALTER TABLE auc_support_thread ADD COLUMN assignee VARCHAR(64) DEFAULT NULL COMMENT ''接管坐席账号''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_thread' AND column_name='state_changed_at')=0,
  'ALTER TABLE auc_support_thread ADD COLUMN state_changed_at DATETIME DEFAULT NULL COMMENT ''状态变更时间，用于后台等待时长''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;

-- 2) auc_support_message：来源与追溯。source 决定三端怎么标注这条消息（《人工智能生成合成内容标识办法》要求 AI 回复显式标识），
--    reply_to 把 AI 回复挂回触发它的用户消息，feedback 是最便宜也最可靠的"未解决"信号。
--    AI 消息的 sender_role 写 'ai'（不是 'admin'），列宽 VARCHAR(10) 够用，不需要改列。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_message' AND column_name='source')=0,
  'ALTER TABLE auc_support_message ADD COLUMN source VARCHAR(10) NOT NULL DEFAULT ''human'' COMMENT ''human/ai/system''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_message' AND column_name='reply_to')=0,
  'ALTER TABLE auc_support_message ADD COLUMN reply_to BIGINT DEFAULT NULL COMMENT ''AI 回复对应的用户消息号''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_message' AND column_name='knowledge_id')=0,
  'ALTER TABLE auc_support_message ADD COLUMN knowledge_id BIGINT DEFAULT NULL COMMENT ''本条回复引用的知识库条目''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema=DATABASE() AND table_name='auc_support_message' AND column_name='feedback')=0,
  'ALTER TABLE auc_support_message ADD COLUMN feedback VARCHAR(10) DEFAULT NULL COMMENT ''solved/unsolved，用户对 AI 回复的评价''', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;

-- 3) 存量会话兜底：老会话是一条长期记录，session_start_id 留 0 会让"本次咨询"覆盖全部历史，
--    轮数统计和转人工判断都会从一开始就不准。把起点放到当前最后一条消息上，等于"历史归档，新咨询从下一条算起"。
--    重复执行安全：跑过一次之后这些行的 session_start_id 已经不是 0；新会话建出来时 last_message_id 也是 0，不受影响。
UPDATE auc_support_thread SET session_start_id=last_message_id WHERE session_start_id=0 AND last_message_id>0;

-- 4) AI 任务队列。照抄 auc_goods_translation 的租约模型：pending -> processing(带 lease_token 与 retry_at) -> done/failed/skipped。
--    message_id 唯一索引是唯一的去重手段：send() 事务里 INSERT IGNORE 一行，重试、并发、重放都只会有一条任务。
CREATE TABLE IF NOT EXISTS auc_support_ai_task (
  task_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  message_id BIGINT NOT NULL COMMENT '触发本次任务的用户消息',
  status VARCHAR(12) NOT NULL DEFAULT 'pending' COMMENT 'pending/processing/done/failed/skipped',
  attempts TINYINT NOT NULL DEFAULT 0,
  lease_token VARCHAR(64) DEFAULT NULL,
  retry_at DATETIME DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_support_ai_message(message_id),
  KEY idx_support_ai_task_queue(status,attempts,retry_at),
  KEY idx_support_ai_task_user(user_id,status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 5) 知识库。检索只看 status='published' 与 role_scope，所以状态索引放在最前；
--    question+aliases 与 answer 分成两个全文索引，是为了给"问句命中"更高的权重，而不是把整行揉成一个词袋。
CREATE TABLE IF NOT EXISTS auc_support_knowledge (
  knowledge_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  category VARCHAR(64) DEFAULT NULL,
  question VARCHAR(255) NOT NULL,
  aliases TEXT COMMENT '其它问法，换行分隔',
  answer TEXT NOT NULL,
  role_scope VARCHAR(10) NOT NULL DEFAULT 'all' COMMENT 'all/buyer/merchant',
  status VARCHAR(10) NOT NULL DEFAULT 'draft' COMMENT 'draft/published/offline',
  version INT NOT NULL DEFAULT 1,
  created_by VARCHAR(64) DEFAULT NULL,
  updated_by VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_support_knowledge_status(status,role_scope),
  FULLTEXT KEY ft_support_knowledge_q(question,aliases) WITH PARSER ngram,
  FULLTEXT KEY ft_support_knowledge_a(answer) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- 建表之前就存在过一张没有全文索引的同名表时（早期草稿库），补上索引；正常首次执行这两段都是 SELECT 1。
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema=DATABASE() AND table_name='auc_support_knowledge' AND index_name='ft_support_knowledge_q')=0,
  'ALTER TABLE auc_support_knowledge ADD FULLTEXT KEY ft_support_knowledge_q(question,aliases) WITH PARSER ngram', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema=DATABASE() AND table_name='auc_support_knowledge' AND index_name='ft_support_knowledge_a')=0,
  'ALTER TABLE auc_support_knowledge ADD FULLTEXT KEY ft_support_knowledge_a(answer) WITH PARSER ngram', 'SELECT 1');
PREPARE migration FROM @ddl; EXECUTE migration; DEALLOCATE PREPARE migration;

-- 6) 调用日志。每日 token 上限按 created_at 当天求和，所以 created_at 单独建索引；
--    result='knowledge' 表示这一轮是知识库直接答的、根本没调模型，这条是"没有密钥也能工作"的证据。
CREATE TABLE IF NOT EXISTS auc_support_ai_log (
  log_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL DEFAULT 0,
  message_id BIGINT NOT NULL DEFAULT 0,
  provider VARCHAR(32) DEFAULT NULL,
  model VARCHAR(64) DEFAULT NULL,
  prompt_tokens INT NOT NULL DEFAULT 0,
  completion_tokens INT NOT NULL DEFAULT 0,
  elapsed_ms INT NOT NULL DEFAULT 0,
  result VARCHAR(10) NOT NULL DEFAULT 'ok' COMMENT 'ok/failed/skipped/knowledge',
  note VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_support_ai_log_day(created_at),
  KEY idx_support_ai_log_user(user_id,message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 7) 运营开关单行配置。enabled 与配置文件里的 auction.support.ai.enabled 是"与"关系：
--    配置文件是部署闸（没密钥就关死），这一行是运营闸（后台一键停用）。daily_token_limit=0 表示不限额。
CREATE TABLE IF NOT EXISTS auc_support_ai_config (
  id TINYINT NOT NULL PRIMARY KEY,
  enabled TINYINT NOT NULL DEFAULT 0,
  welcome VARCHAR(500) NOT NULL DEFAULT '',
  service_hours VARCHAR(100) NOT NULL DEFAULT '',
  daily_token_limit INT NOT NULL DEFAULT 0 COMMENT '每日 token 上限，0=不限',
  handoff_keywords TEXT COMMENT '强制转人工关键词，换行分隔',
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- 种子行只在不存在时写入，重复执行不会覆盖运营改过的值。enabled=0：迁移执行完客服行为与现在完全一致。
INSERT IGNORE INTO auc_support_ai_config(id,enabled,welcome,service_hours,daily_token_limit,handoff_keywords)
VALUES(1,0,'您好，我是翰艺拍卖 AI 问答助手（人工智能生成）。拍卖规则、保证金、出价、订单与物流都可以问我；需要人工时随时回复"转人工"。','工作日 9:00-18:00',200000,
'转人工\n人工\n真人\n投诉\n举报\n退款\n退货\n纠纷\n维权\n起诉\n赔偿\n账户被盗\n扣款\n估价\n鉴定\n真伪\nhuman\nagent\nreal person\ncomplaint\nrefund');

-- 8) 运维手工操作（不自动执行）
--    临时停用 AI（保留人工客服）：UPDATE auc_support_ai_config SET enabled=0 WHERE id=1;
--    把卡死的任务放回队列：UPDATE auc_support_ai_task SET status='pending',attempts=0,retry_at=NULL,lease_token=NULL WHERE status='processing' AND retry_at<NOW();
--    某会话彻底交人工：UPDATE auc_support_thread SET state='human',state_version=state_version+1,state_changed_at=NOW() WHERE user_id=?;
--    知识库改过 ngram_token_size 之后重建索引：ALTER TABLE auc_support_knowledge DROP KEY ft_support_knowledge_q, ADD FULLTEXT KEY ft_support_knowledge_q(question,aliases) WITH PARSER ngram;
