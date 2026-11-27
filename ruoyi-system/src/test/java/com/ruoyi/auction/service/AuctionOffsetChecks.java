package com.ruoyi.auction.service;

import java.util.*;
import com.alibaba.fastjson2.JSON;
import static com.ruoyi.auction.service.TradeTermsChecks.*;

/** Exercises real settlement/payment services with isolated in-memory balances, never production funds. */
public final class AuctionOffsetChecks {
    static Fixture fixture(String shipping) {
        Fixture f = new Fixture("offset");
        f.goods.put("tradeTerms", terms(shipping));
        Map<String,Object> policy = config("offset");
        policy.put("base", "goods_price"); policy.put("penaltyPercent", "100");
        f.auction.put("ruleSnapshot", JSON.toJSONString(AuctionTradeRules.create(policy, "10", decimal("1000"), f.goods)));
        return f;
    }
    static Map<String,Object> accept(String freight) { return map("accepted",true,"addressId",1L,"freightAmount",freight); }
    public static void main(String[] args) throws Exception {
        Fixture f = fixture("paid"); AuctionAppService app = service(AuctionAppService.class,f.mapper);
        String notice = String.join(" ", AuctionTradeRules.describe(f.auction.get("ruleSnapshot")));
        if (!notice.contains("24小时内完成全额付款") || !notice.contains("保证金自动计入货款") || !notice.contains("核实后扣罚保证金的100%") || notice.contains("不能抵扣")) throw new AssertionError(notice);
        app.payDeposit("1",9L,accept("12.50")); app.payDeposit("2",9L,accept("12.50"));
        service(AuctionLifecycleService.class,f.mapper).advanceAuctions();
        money(f.order.get("goodsAmount"),"1500"); money(f.order.get("payAmount"),"1412.50"); money(f.order.get("discountAmount"),"100");
        long hours = (((Date) f.order.get("paymentDeadline")).getTime()-System.currentTimeMillis())/3600000;
        if (hours < 23 || hours > 24) throw new AssertionError("Wrong deadline");
        money(f.users.get(1L).get("balance"),"9900"); money(f.users.get(1L).get("frozenBalance"),"100");
        money(f.users.get(2L).get("balance"),"10000"); money(f.users.get(2L).get("frozenBalance"),"0");
        equal(f.deposits.get(1).get("status"),"released");
        app.createPayment("1",77L,map("channel","balance"));
        money(f.users.get(1L).get("balance"),"8487.50"); money(f.users.get(1L).get("frozenBalance"),"0");
        equal(f.order.get("status"),"pending_shipment"); equal(f.deposits.get(0).get("status"),"applied");
        equal(f.ledger.stream().filter(tx -> "deposit_apply".equals(tx.get("txType"))).count(),1L);
        int writes = f.ledger.size();
        reject(() -> app.createPayment("1",77L,map("channel","balance")));
        DepositSettlement.onOrder(f.mapper,f.order,"paid");
        DepositSettlement.onOrder(f.mapper,f.order,"received");
        service(AuctionLifecycleService.class,f.mapper).advanceAuctions();
        equal(f.ledger.size(),writes); equal(f.orderCount,1);

        for (String action : Arrays.asList("forfeit_deposit", "refund_deposit")) {
            Fixture timeout = fixture("paid"); AuctionAppService buyer = service(AuctionAppService.class,timeout.mapper);
            buyer.payDeposit("1",9L,accept("12.50"));
            AuctionLifecycleService jobs = service(AuctionLifecycleService.class,timeout.mapper);
            jobs.advanceAuctions(); timeout.order.put("paymentDeadline",new Date(0));
            reject(() -> buyer.createPayment("1",77L,map("channel","balance")));
            jobs.advanceOrders(); jobs.advanceOrders();
            equal(timeout.order.get("status"),"cancelled"); equal(timeout.deposits.get(0).get("status"),"review");
            money(timeout.users.get(1L).get("balance"),"9900"); money(timeout.users.get(1L).get("frozenBalance"),"100");
            equal(timeout.goods.get("stock"),5);
            Map<String,Object> record = new HashMap<>(timeout.deposits.get(0));
            reject(() -> DepositSettlement.resolve(timeout.mapper,record,action,"", "test"));
            DepositSettlement.resolve(timeout.mapper,record,action,"Isolated test verified evidence", "test");
            reject(() -> DepositSettlement.resolve(timeout.mapper,record,action,"Duplicate test", "test"));
            money(timeout.users.get(1L).get("balance"),action.equals("forfeit_deposit")?"9900":"10000");
            money(timeout.users.get(1L).get("frozenBalance"),"0");
        }
        // A goods-price based guarantee can exceed a low winning price. Do not offset freight.
        Fixture excess = fixture("paid"); excess.auction.put("currentPrice","80");
        AuctionAppService excessBuyer = service(AuctionAppService.class,excess.mapper);
        excessBuyer.payDeposit("1",9L,accept("12.50"));
        service(AuctionLifecycleService.class,excess.mapper).advanceAuctions();
        money(excess.order.get("discountAmount"),"80"); money(excess.order.get("payAmount"),"12.50");
        excessBuyer.createPayment("1",77L,map("channel","balance"));
        money(excess.users.get(1L).get("balance"),"9907.50"); money(excess.users.get(1L).get("frozenBalance"),"0");

        Fixture zero = fixture("free"); zero.auction.put("currentPrice","80");
        service(AuctionAppService.class,zero.mapper).payDeposit("1",9L,accept("0"));
        service(AuctionLifecycleService.class,zero.mapper).advanceAuctions();
        money(zero.order.get("payAmount"),"0"); equal(zero.order.get("status"),"pending_shipment");
        equal(zero.deposits.get(0).get("status"),"applied");
        money(zero.users.get(1L).get("balance"),"9920"); money(zero.users.get(1L).get("frozenBalance"),"0");
        writes = zero.ledger.size(); DepositSettlement.onOrder(zero.mapper,zero.order,"paid"); equal(zero.ledger.size(),writes);
        System.out.println("Auction offset checks passed: 24h, winner tail payment, loser original balance refund, verified 100% penalty, surplus, zero-tail and duplicate safety.");
    }
}
