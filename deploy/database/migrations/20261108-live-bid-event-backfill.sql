-- Run after 20261108-live-bid-events.sql. Restore only bids proven by their
-- existing room audit and lot binding. This single InnoDB statement is atomic.
-- Existing public events, auction results, balances and orders are untouched.
INSERT INTO live_event (room_id,kind,payload,user_id,bid_id,created_at)
SELECT l.room_id,'bid',
       JSON_OBJECT(
         'bidId',b.bid_id,
         'auctionId',b.auction_id,
         'nickname',CASE
           WHEN u.nickname IS NULL THEN '藏***'
           WHEN u.nickname='' THEN '藏友***'
           ELSE CONCAT(LEFT(u.nickname,1),'***') END,
         'amount',CAST(b.amount AS CHAR),
         'currency','CNY',
         'automatic',JSON_EXTRACT(IF(EXISTS(
           SELECT 1 FROM live_audit proxy
           WHERE proxy.room_id=l.room_id AND proxy.action='proxy_bid'
             AND proxy.subject_id=b.bid_id AND proxy.actor=CONCAT('user:',b.user_id)
         ),'true','false'),'$'),
         'historical',JSON_EXTRACT('true','$')
       ),b.user_id,b.bid_id,b.created_at
FROM auc_bid b
JOIN auc_auction a ON a.auction_id=b.auction_id
JOIN live_lot l ON l.auction_id=b.auction_id
LEFT JOIN auc_user u ON u.user_id=b.user_id
WHERE JSON_UNQUOTE(JSON_EXTRACT(a.rule_snapshot,'$.channel'))='live'
  AND EXISTS (
    SELECT 1 FROM live_audit evidence
    WHERE evidence.room_id=l.room_id AND evidence.action='bid'
      AND evidence.subject_id=b.bid_id AND evidence.actor=CONCAT('user:',b.user_id)
      AND JSON_UNQUOTE(JSON_EXTRACT(evidence.detail,'$.auctionId'))=CAST(b.auction_id AS CHAR)
  )
  AND NOT EXISTS (
    SELECT 1 FROM live_event existing
    WHERE existing.room_id=l.room_id AND existing.bid_id=b.bid_id
  )
ORDER BY b.created_at,b.bid_id
ON DUPLICATE KEY UPDATE bid_id=live_event.bid_id;
