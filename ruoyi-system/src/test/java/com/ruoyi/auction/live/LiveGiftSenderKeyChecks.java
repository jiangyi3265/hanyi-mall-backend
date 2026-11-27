package com.ruoyi.auction.live;

import static com.ruoyi.auction.live.LiveRules.require;

/** Standalone unit check for room-scoped opaque gift senderKey generation. */
public class LiveGiftSenderKeyChecks {
    public static void main(String[] args) {
        LiveCommerce configured = new LiveCommerce();
        configured.senderSecret = "local-test-secret-only";
        String k1 = configured.senderKey(10L, 1001L);
        String k1Repeat = configured.senderKey(10L, 1001L);
        String k2SameRoom = configured.senderKey(10L, 1002L);
        String k1OtherRoom = configured.senderKey(11L, 1001L);

        require(k1.matches("s_[0-9a-f]{16}"), "senderKey must use opaque s_<16hex> format");
        require(k1.equals(k1Repeat), "same room + same user must stay stable for combo coalescing");
        require(!k1.equals(k2SameRoom), "distinct buyers in the same room must not collide");
        require(!k1.equals(k1OtherRoom), "senderKey must be room-scoped");
        require(!k1.contains("1001") && !k2SameRoom.contains("1002"), "senderKey must never contain raw userId");

        LiveCommerce rotated = new LiveCommerce();
        rotated.senderSecret = "another-local-secret";
        require(!k1.equals(rotated.senderKey(10L, 1001L)), "senderKey must depend on server secret");

        LiveCommerce fallback = new LiveCommerce();
        fallback.senderSecret = "";
        String fb1 = fallback.senderKey(10L, 1001L);
        String fb2 = fallback.senderKey(10L, 1002L);
        require(fb1.matches("s_[0-9a-f]{16}") && fb1.equals(fallback.senderKey(10L, 1001L)), "ephemeral fallback secret must stay stable in-process");
        require(!fb1.equals(fb2) && !fb1.equals(k1), "ephemeral fallback must separate users and differ from configured secret");

        System.out.println("PASS LiveGiftSenderKeyChecks: opaque format, stability, same-surname separation, room isolation, secret binding, ephemeral fallback");
    }
}
