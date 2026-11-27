package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Room honours use the points recorded when a gift was delivered. */
final class LiveGiftMembership {
    static final List<Integer> THRESHOLDS = List.of(1, 100, 500, 2000, 10000);
    private static final String SCORE = "SELECT COALESCE(SUM(g.points),0) AS giftPoints FROM live_entry g"
            + " WHERE g.kind='gift' AND g.status='completed' AND g.room_id=";
    static final String RANK_SCORE = "(" + SCORE + "e.room_id AND g.user_id=e.user_id) AS giftScore";

    static BigDecimal points(LiveStore db, long roomId, long userId) {
        return (BigDecimal) db.one(SCORE + "? AND g.user_id=?", roomId, userId).get("giftPoints");
    }

    static int level(BigDecimal points) {
        int level = 0;
        for (int threshold : THRESHOLDS) {
            if (points.compareTo(BigDecimal.valueOf(threshold)) < 0) break;
            level++;
        }
        return level;
    }

    static List<Map<String,Object>> badgeRanks(List<Map<String,Object>> rows) {
        for (Map<String,Object> row : rows) {
            BigDecimal score = (BigDecimal) row.remove("giftScore");
            row.put("memberLevel", level(score));
        }
        return rows;
    }
}
