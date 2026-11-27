package com.ruoyi.auction.service;

import java.util.Date;

/** Anti-sniping uses the locked auction deadline, never a client-supplied clock. */
public final class AuctionExtension {
    public static final long WINDOW_MS = 5 * 60_000L;
    public static final long MAX_MS = 30 * 60_000L;
    public static final String RULE = "延时规则：距当前结束时间不超过5分钟时，每次有效出价将结束时间延至出价后5分钟；可重复触发，单件累计最多延长30分钟。达到原定结束时间后30分钟的上限即结束，即使最后一次出价不足5分钟。";
    private AuctionExtension() { }

    public static boolean hasEnded(Object value, Date now) {
        // MySQL DATETIME maps to LocalDateTime, not always java.util.Date.
        Date end;
        if (value instanceof Date) end = (Date) value;
        else if (value instanceof java.time.LocalDateTime) end = java.sql.Timestamp.valueOf((java.time.LocalDateTime) value);
        else return false; // Unknown clock must not settle funds.
        return !end.after(now);
    }

    public static Date nextEnd(Date original, Date current, Date now) {
        if (current == null || now == null) throw new IllegalArgumentException("Missing auction clock");
        if (original == null) original = current;
        long remaining = current.getTime() - now.getTime();
        if (remaining <= 0 || remaining > WINDOW_MS) return current;
        long cap = Math.addExact(original.getTime(), MAX_MS);
        long candidate = Math.min(Math.addExact(now.getTime(), WINDOW_MS), cap);
        // The schema stores DATETIME to whole seconds. Never round upward past the hard cap.
        return new Date(Math.max(current.getTime(), (candidate / 1000) * 1000));
    }
}
