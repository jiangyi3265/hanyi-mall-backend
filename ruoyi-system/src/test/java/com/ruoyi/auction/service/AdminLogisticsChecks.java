package com.ruoyi.auction.service;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** Isolated service checks; no database, provider calls or production orders. */
public final class AdminLogisticsChecks {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static Map<String, Object> row(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i += 2) result.put((String) values[i], values[i + 1]);
        return result;
    }

    private static void inject(Object target, String name, Object value) throws Exception {
        Field field = AuctionAdminService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void reject(Runnable action) {
        try { action.run(); throw new AssertionError("Invalid order scope accepted"); }
        catch (ServiceException expected) { }
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        List<String> calls = new ArrayList<>();
        Map<String, Object> stored = row("orderId", 10L, "shipmentId", 100L,
                "carrierCode", "yunda", "carrierName", "韵达快递", "trackingNo", "QA-ADMIN-1",
                "traceJson", "{\"items\":[{\"context\":\"cached route\"}]}", "traceState", "0",
                "traceMessage", "provider transport credential-like diagnostics",
                "providerSalt", "must-not-return", "addressSnapshot", "must-not-return");
        AuctionMapper mapper = (AuctionMapper) Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),
                new Class<?>[] { AuctionMapper.class }, (proxy, method, params) -> {
                    calls.add(method.getName());
                    switch (method.getName()) {
                    case "selectOrder":
                        Long id = (Long) params[0];
                        if (id.equals(404L)) return null;
                        return row("orderId", id, "orderNo", "QA-ORDER-" + id,
                                "status", id.equals(12L) ? "pending_shipment" : "shipped",
                                "merchantId", id.equals(11L) ? 99L : 7L, "addressSnapshot", "private");
                    case "selectPlatformShop": return row("merchantId", 7L);
                    case "selectShipment": return params[0].equals(12L) ? null : new LinkedHashMap<>(stored);
                    default: throw new AssertionError("Unexpected mapper access: " + method.getName());
                    }
                });
        AuctionAdminService admin = new AuctionAdminService();
        inject(admin, "mapper", mapper);
        inject(admin, "kuaidi100", new Kuaidi100Service() {
            @Override public void refreshIfDue(Long id) {
                calls.add("refreshIfDue");
                check(id.equals(10L), "Refresh uses validated order id");
                stored.put("traceJson", "{\"items\":[{\"context\":\"fresh route\"}]}");
            }
        });

        Map<String, Object> data = admin.orderLogistics(10L, false, true);
        check(calls.equals(Arrays.asList("selectOrder", "selectPlatformShop", "selectShipment")),
                "Cached reads must not call provider");
        check(((Map<?, ?>) data.get("order")).keySet().equals(
                new java.util.LinkedHashSet<>(Arrays.asList("orderId", "orderNo", "status"))),
                "Order response contains only safe summary fields");
        Map<String, Object> shipment = (Map<String, Object>) data.get("shipment");
        check(!shipment.containsKey("providerSalt") && !shipment.containsKey("addressSnapshot"),
                "Provider secrets and private contact fields must not be exposed");
        check("暂未取得新的运输记录，请稍后刷新".equals(shipment.get("traceMessage")),
                "Provider diagnostic text is redacted");
        check(shipment.get("traceJson").toString().contains("cached route"), "Cached route retained");

        calls.clear();
        data = admin.orderLogistics(10L, true, true);
        check(calls.equals(Arrays.asList("selectOrder", "selectPlatformShop", "refreshIfDue", "selectShipment")),
                "Refresh must validate order and scope before rate-limited query, then reread persisted route");
        check(((Map<?, ?>) data.get("shipment")).get("traceJson").toString().contains("fresh route"),
                "Fresh query result is included in same response");

        calls.clear();
        reject(() -> admin.orderLogistics(404L, true, true));
        check(calls.equals(Arrays.asList("selectOrder")), "Missing order never reaches provider or shipment");
        calls.clear();
        reject(() -> admin.orderLogistics(11L, true, true));
        check(calls.equals(Arrays.asList("selectOrder", "selectPlatformShop")),
                "Nonofficial order never reaches provider in official context");
        calls.clear();
        check(admin.orderLogistics(12L, false, true).get("shipment") == null,
                "Unshipped order returns null shipment");
        calls.clear();
        admin.orderLogistics(11L, false, false);
        check(calls.equals(Arrays.asList("selectOrder", "selectShipment")),
                "General admin fulfillment supports merchant orders");
        stored.put("traceMessage", null);
        shipment = (Map<String, Object>) admin.orderLogistics(10L, false, false).get("shipment");
        check("".equals(shipment.get("traceMessage")), "Successful trace has no error notice");
        System.out.println("PASS: cached routes, ordered refresh, official order scope, missing/unshipped orders, public-field allowlist and error redaction");
    }
}
