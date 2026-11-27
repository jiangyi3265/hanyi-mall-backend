package com.ruoyi.auction.live;

import com.ruoyi.auction.service.OrderSettlement;
import com.ruoyi.auction.service.ShopFunds;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
import static com.ruoyi.auction.live.LiveRules.map;

public class ShopFundsChecks {
    private final LiveFlowChecks f = new LiveFlowChecks();
    private final com.ruoyi.auction.service.AuctionAdminService admin = new com.ruoyi.auction.service.AuctionAdminService();

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))
            throw new IllegalArgumentException("Local test database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        ShopFundsChecks test = new ShopFundsChecks();
        test.f.setup(args[0]);
        set(test.admin,"mapper",test.f.mapper);
        set(test.admin,"liveStore",test.f.db);
        set(test.admin,"shopFunds",new ShopFunds(test.f.db,test.f.tx));
        test.f.tx.executeWithoutResult(status -> {
            try { test.finances(); } finally { status.setRollbackOnly(); }
        });
        System.out.println("PASS: post-platform-commission split excluding freight, own-store sale, frozen rate, duplicate receipt, seller-only withdrawal gate, deposit top-up, close blockers and 30-calendar-day refund to original personal balance");
    }

    private void finances() {
        ShopFunds funds = new ShopFunds(f.db, f.tx);
        f.db.update("UPDATE auc_app_config SET config_value=JSON_SET(config_value,'$.mallCommissionRate',5) WHERE config_key='business.fees'");
        long merchant = f.db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'Seller','approved')", f.other);
        funds.changeBond(40,"test");
        funds.rate(merchant,20);
        Map<String,Object> sale = order(merchant);
        long oid = ((Number)sale.get("orderId")).longValue();
        OrderSettlement.snapshot(f.mapper,sale);
        eq(f.mapper.assignShopHost(oid,f.room),1);
        funds.rate(merchant,30);
        eq(f.mapper.assignShopHost(oid,f.room),0);
        OrderSettlement.receive(f.mapper,sale);
        OrderSettlement.receive(f.mapper,sale);
        eq(funds.account(merchant).get("available"),"86.00");
        eq(f.db.one("SELECT available FROM live_income_account WHERE user_id=?",f.host).get("available"),"19.00");
        eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SHOP_"+oid),1);
        Map<String,Object> own = order(merchant);
        OrderSettlement.snapshot(f.mapper,own);
        OrderSettlement.receive(f.mapper,own);
        eq(funds.account(merchant).get("available"),"191.00");
        denied(() -> funds.freeze(f.other,oid,new BigDecimal("191")));
        Map<String,Object> personal = f.app.withdraw(f.otherToken,withdrawal("balance","5"));
        eq(balance(f.other),"9995.00");
        admin.action("withdrawals",((Number)personal.get("withdrawalId")).longValue(),map("action","reject","reason","test"),"test");
        eq(balance(f.other),"10000.00");
        denied(() -> funds.payBond(f.other,39));
        funds.payBond(f.other,40);
        funds.payBond(f.other,40);
        funds.changeBond(50,"test");
        funds.payBond(f.other,10);
        eq(balance(f.other),"9950.00");
        denied(() -> funds.close(f.other));
        Map<String,Object> storeWithdrawal=f.app.withdraw(f.otherToken,withdrawal("shop_income","191"));
        long first=((Number)storeWithdrawal.get("withdrawalId")).longValue();
        eq(admin.get("withdrawals",first).get("fundSourceLabel"),"店铺货款");
        denied(() -> funds.close(f.other));
        admin.action("withdrawals",first,map("action","reject","reason","test"),"test");
        eq(funds.account(merchant).get("available"),"191.00");
        long wid=((Number)f.app.withdraw(f.otherToken,withdrawal("shop_income","191")).get("withdrawalId")).longValue();
        admin.action("withdrawals",wid,map("action","approve"),"test");
        admin.action("withdrawals",wid,map("action","pay"),"test");
        denied(() -> funds.finish(wid,true));
        long gid = LiveShopChecks.goods(f,merchant,"normal","approved");
        denied(() -> funds.close(f.other));
        f.db.update("UPDATE auc_goods SET status='off_sale' WHERE goods_id=?",gid);
        long incomplete = ((Number)order(merchant).get("orderId")).longValue();
        f.db.update("UPDATE auc_order SET status='shipped' WHERE order_id=?",incomplete);
        denied(() -> funds.close(f.other));
        f.db.update("UPDATE auc_order SET status='completed' WHERE order_id=?",incomplete);
        funds.close(f.other);
        funds.close(f.other);
        eq(f.db.count("SELECT DATEDIFF(refund_at,requested_at) FROM auc_shop_closure WHERE merchant_id=?",merchant),30);
        funds.refundDue(merchant);
        eq(balance(f.other),"9950.00");
        f.db.update("UPDATE auc_shop_closure SET refund_at=NOW()-INTERVAL 1 SECOND WHERE merchant_id=?",merchant);
        funds.refundDue(merchant);
        funds.refundDue(merchant);
        eq(balance(f.other),"10000.00");
        eq(f.db.one("SELECT status FROM auc_merchant WHERE merchant_id=?",merchant).get("status"),"closed");
        eq(f.db.count("SELECT COUNT(*) FROM auc_wallet_tx WHERE user_id=? AND tx_type='shop_bond_refund'",f.other),2);
        long platform = com.ruoyi.auction.service.PlatformShop.merchantId(f.mapper);
        f.mapper.creditShop(platform,new BigDecimal("5"));
        Map<String,Object> forged=withdrawal("balance","5");
        forged.put("merchantId",merchant);
        long official=((Number)f.app.requestOfficialWithdrawal(forged).get("withdrawalId")).longValue();
        eq(f.db.count("SELECT merchant_id FROM auc_shop_fund_withdrawal WHERE withdrawal_id=?",official),platform);
        admin.action("withdrawals",official,map("action","reject","reason","local"),"test");
    }

    private Map<String,Object> withdrawal(String source,String amount) {
        Map<String,Object> body=com.ruoyi.auction.service.BusinessFees.withdrawal(amount,"3");
        body.putAll(map("fundSource",source,"accountName","测试商户","bankName","测试银行","bankAccount","0000000000000000"));
        return body;
    }

    private Object balance(long uid) {
        return f.db.one("SELECT balance FROM auc_user WHERE user_id=?",uid).get("balance");
    }
    private Map<String,Object> order(long mid) {
        String number="TEST"+UUID.randomUUID().toString().replace("-","");
        long oid=f.db.insert("INSERT INTO auc_order(order_no,user_id,merchant_id,goods_amount,freight_amount,pay_amount,address_snapshot,status,paid_at) VALUES(?,?,?,100,10,110,'{}','received',NOW())",number,f.buyer,mid);
        f.db.update("INSERT INTO auc_payment(payment_no,order_id,user_id,channel,amount,status,paid_at) VALUES(?,?,?,'balance',110,'success',NOW())",number,oid,f.buyer);
        return map("orderId",oid,"orderType","normal","merchantId",mid);
    }
}
