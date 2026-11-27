-- Phase 3 catalogue follow-up. Repeatable; nothing operations already changed is touched.
-- 1. The requirement lists two prices per paid appraisal tier (9.9/19.9, 39/59, 99/168). The first
--    migration seeded one price per tier; this adds the lower price of each tier, disabled like the rest.
--    A tier at that level and price (enabled, disabled or archived) is never inserted again.
INSERT INTO live_product(kind,name,name_en,price,priority,duration_seconds,effect,effect_seconds,points,ranked,broadcast,enabled,benefits,benefits_en,report_enabled,sort_order)
SELECT t.* FROM (
 SELECT 'tier' kind,'快速鉴宝（单件）' name,'Quick appraisal (one item)' name_en,9.90 price,1 priority,60 duration_seconds,'static' effect,3 effect_seconds,10 points,1 ranked,0 broadcast,0 enabled,'单件藏品口头点评，60秒' benefits,'Verbal comments on one item, 60 seconds' benefits_en,0 report_enabled,11 sort_order
 UNION ALL SELECT 'tier','专业细鉴（单件）','Detailed appraisal (one item)',39,2,120,'static',3,40,1,0,0,'单件细节和年代参考，120秒','Detailed comments and estimated period for one item, 120 seconds',0,21
 UNION ALL SELECT 'tier','专家深度鉴宝（单件）','Expert appraisal (one item)',99,3,300,'static',3,100,1,0,0,'单件深度交流及电子说明，默认300秒，可由运营修改','One item in depth with written notes; default 300 seconds, editable by operations',1,31
) t WHERE NOT EXISTS (SELECT 1 FROM live_product p WHERE p.kind='tier' AND p.priority=t.priority AND p.price=t.price)
ORDER BY t.sort_order;
-- Panel order is kind, sort_order, id: slot the untouched original tiers after their new lower price.
UPDATE live_product SET sort_order=12 WHERE kind='tier' AND name='快速鉴宝' AND priority=1 AND price=19.90 AND sort_order=1;
UPDATE live_product SET sort_order=22 WHERE kind='tier' AND name='专业细鉴' AND priority=2 AND price=59 AND sort_order=2;
UPDATE live_product SET sort_order=32 WHERE kind='tier' AND name='专家深度鉴宝' AND priority=3 AND price=168 AND sort_order=3;
-- 2. L4 gifts are "pop-up animation + danmaku" in the requirement; the seeds used the room banner.
--    Only the two seeded L4 templates still carrying the seeded effect and wording change.
UPDATE live_product SET effect='popup',benefits='弹窗动画展示',benefits_en='Pop-up animation'
 WHERE kind='gift' AND priority=4 AND effect='banner' AND benefits='本场横幅展示'
 AND ((name='L4 致敬' AND price=168) OR (name='L4 玉璧' AND price=99));
