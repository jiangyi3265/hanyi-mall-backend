-- 「AI 客服」统一改称「AI 问答」（2026-09-20，甲方要求，与微信「深度合成-AI问答」类目说法一致）。
-- 只改文案：后台两个菜单名与备注、默认欢迎语。可重复执行；运营已自行改过的欢迎语不覆盖。
SET NAMES utf8mb4;

UPDATE sys_menu SET menu_name='AI 问答知识库',remark='AI 问答引用的问答库：录入、发布停用、试搜' WHERE menu_id=16111;
UPDATE sys_menu SET menu_name='AI 问答设置',remark='AI 问答总开关、欢迎语、转人工关键词与近 7 天用量' WHERE menu_id=16112;

-- 欢迎语只在仍是初版默认值时替换，改过的保持不动。
UPDATE auc_support_ai_config
SET welcome='您好，我是翰艺拍卖 AI 问答助手（人工智能生成）。拍卖规则、保证金、出价、订单与物流都可以问我；需要人工时随时回复"转人工"。'
WHERE id=1 AND welcome='您好，我是翰艺拍卖 AI 助手（人工智能生成）。拍卖规则、保证金、出价、订单与物流都可以问我；需要人工时随时回复"转人工"。';
