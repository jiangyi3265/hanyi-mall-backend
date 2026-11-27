-- Phase 3 gift ladder: every price point in the requirement (L1 1/2/5, L2 9.9/19.9, L3 29/39/59,
-- L4 99/168, L5 299/520/999, L6 1314/3999/5200/9999). Adds the 11 prices missing beside the six original
-- templates. All stay disabled until operations confirm names, artwork and points.
-- Points follow the originals: price x level weight (1.0/1.2/1.3/1.4/1.7/2.0), two significant figures.
-- Repeatable: a level and price that already has a gift (enabled, disabled or archived) is never inserted again.
INSERT INTO live_product(kind,name,name_en,price,priority,duration_seconds,effect,effect_seconds,points,ranked,broadcast,enabled,benefits,benefits_en,report_enabled,sort_order)
SELECT t.* FROM (
 SELECT 'gift' kind,'L1 清茶' name,'L1 Tea' name_en,2.00 price,1 priority,60 duration_seconds,'static' effect,3 effect_seconds,2 points,1 ranked,0 broadcast,0 enabled,'基础礼物' benefits,'Basic gift' benefits_en,0 report_enabled,12 sort_order
 UNION ALL SELECT 'gift','L1 墨香','L1 Ink',5,1,60,'static',3,5,1,0,0,'基础礼物','Basic gift',0,13
 UNION ALL SELECT 'gift','L2 折扇','L2 Folding Fan',19.9,2,60,'float',3,24,1,0,0,'浮动展示','Floating effect',0,22
 UNION ALL SELECT 'gift','L3 印章','L3 Seal',29,3,60,'fullscreen',3,38,1,0,0,'全屏展示','Full-screen effect',0,31
 UNION ALL SELECT 'gift','L3 青瓷','L3 Celadon',59,3,60,'fullscreen',3,77,1,0,0,'全屏展示','Full-screen effect',0,33
 UNION ALL SELECT 'gift','L4 玉璧','L4 Jade Disc',99,4,60,'banner',5,140,1,0,0,'本场横幅展示','Room banner',0,41
 UNION ALL SELECT 'gift','L5 鎏金','L5 Gilded',299,5,60,'fullscreen',8,510,1,1,0,'直播间广播及全屏展示','Broadcast across live rooms with full-screen effect',0,51
 UNION ALL SELECT 'gift','L5 珊瑚','L5 Coral',999,5,60,'fullscreen',8,1700,1,1,0,'直播间广播及全屏展示','Broadcast across live rooms with full-screen effect',0,53
 UNION ALL SELECT 'gift','L6 龙凤','L6 Dragon and Phoenix',3999,6,60,'banner',12,8000,1,1,0,'直播间广播及置顶横幅','Broadcast across live rooms with a pinned banner',0,62
 UNION ALL SELECT 'gift','L6 金玉','L6 Gold and Jade',5200,6,60,'banner',12,10000,1,1,0,'直播间广播及置顶横幅','Broadcast across live rooms with a pinned banner',0,63
 UNION ALL SELECT 'gift','L6 传世','L6 Heirloom',9999,6,60,'banner',12,20000,1,1,0,'直播间广播及置顶横幅','Broadcast across live rooms with a pinned banner',0,64
) t WHERE NOT EXISTS (SELECT 1 FROM live_product p WHERE p.kind='gift' AND p.priority=t.priority AND p.price=t.price)
ORDER BY t.sort_order;
-- Panel order is kind, sort_order, id. Slot the untouched originals into the ladder (level x 10 + position);
-- a template operations already renamed, repriced or reordered keeps its own sort order.
UPDATE live_product SET sort_order=21 WHERE kind='gift' AND name='L2 喝彩' AND priority=2 AND price=9.90 AND sort_order=12;
UPDATE live_product SET sort_order=32 WHERE kind='gift' AND name='L3 赞赏' AND priority=3 AND price=39 AND sort_order=13;
UPDATE live_product SET sort_order=42 WHERE kind='gift' AND name='L4 致敬' AND priority=4 AND price=168 AND sort_order=14;
UPDATE live_product SET sort_order=52 WHERE kind='gift' AND name='L5 璀璨' AND priority=5 AND price=520 AND sort_order=15;
UPDATE live_product SET sort_order=61 WHERE kind='gift' AND name='L6 皇冠' AND priority=6 AND price=1314 AND sort_order=16;
