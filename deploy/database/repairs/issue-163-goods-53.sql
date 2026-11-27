-- Issue 163: the confirmed supplier is merchant 5 (member 2). Verification only.
SELECT g.goods_id, m.merchant_id, m.name AS supplier, m.user_id AS owner_user_id,
       (m.merchant_id = 5) AS confirmed_supplier, a.auction_id, a.status AS auction_status
  FROM auc_goods g
  JOIN auc_merchant m ON m.merchant_id = g.merchant_id
  LEFT JOIN auc_auction a ON a.goods_id = g.goods_id AND a.auction_id = 73
 WHERE g.goods_id = 53;
