package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import com.ruoyi.auction.service.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Local transactional refund coverage; fixtures use synthetic SQB confirmations, never a provider API. */
public class CreditOrderRefundChecks extends LiveGiftWalletChecks {
    CreditOrderRefundService refunds;
    public static void main(String[]args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Only isolated loopback test database allowed");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        CreditOrderRefundChecks t=new CreditOrderRefundChecks();t.setup(args[0]);t.prepare();t.refundChecks();
        System.out.println("PASS consumption-order refunds: exact original batches, non-withdrawable credit, concurrent repeat safety, stock/settlement/audit atomicity, paid-channel/amount/shipping/settlement/type guards, deposit provenance, and recharge exclusion from sales/GMV");
    }
    long goodsOrder(String type){
        long oid=order(buyer,"10.00",type);
        run(()->{long gid=db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status,trade_terms) VALUES(?,'credit refund fixture','/profile/test.jpg',10,0,?,'on_sale','approved','{}')",PlatformShop.merchantId(mapper),type);
            mapper.insertOrderItem(map("orderId",oid,"goodsId",gid,"skuId",0,"title","credit refund fixture","image","/profile/test.jpg","price",new BigDecimal("10.00"),"quantity",1,"totalAmount",new BigDecimal("10.00")));
            if("auction".equals(type)){
                long aid=db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status) VALUES(?,10,10,1,2,NOW(),DATE_ADD(NOW(),INTERVAL 1 DAY),'ended')",gid);
                db.update("UPDATE auc_order SET auction_id=? WHERE order_id=?",aid,oid);
                db.insert("INSERT INTO auc_deposit(auction_id,user_id,amount,status) VALUES(?,?,2,'released')",aid,buyer);
            }
            OrderSettlement.snapshot(mapper,mapper.selectOrder(oid,buyer));return null;});
        payCredit(oid,buyerToken);return oid;
    }
    Map<String,Object> refund(long oid){return run(()->refunds.refund(oid,"local refund verification","test-credit-refund","10.00"));}
    long stock(long oid){return db.count("SELECT stock FROM auc_goods WHERE goods_id=(SELECT goods_id FROM auc_order_item WHERE order_id=? LIMIT 1)",oid);}
    void noRefund(long oid){BigDecimal prior=credit(buyer);denied(()->refund(oid));moneyEq(credit(buyer),prior.toPlainString());eq(stock(oid),0);}
    void refundChecks()throws Exception {
        refunds=new CreditOrderRefundService();refunds.db=db;refunds.orders=mapper;refunds.wallet=wallet;
        refunds.paymentGuard=new PayPalOrderGuard(){@Override public void requireNoPendingPayment(Long oid){}};
        adult(buyer);Map<String,Object>before=mapper.selectDashboardStats();Map<String,Object>r=recharge(buyer,"500");receive(buyer,r,null);
        Map<String,Object>after=mapper.selectDashboardStats();eq(after.get("todayOrders"),before.get("todayOrders"));moneyEq(after.get("todayGmv"),before.get("todayGmv").toString());
        eq(mapper.selectOrderCounts(map("userId",buyer)).get("total"),0);
        eq(mapper.selectOrders(map("userId",buyer,"limit",100)).size(),0);
        long first=goodsOrder("normal");moneyEq(credit(buyer),"490");
        AuctionAdminService admin=new AuctionAdminService();set(admin,"mapper",mapper);set(admin,"liveStore",db);
        eq(admin.get("orders",first).get("paymentChannel"),"gift_credit");eq(admin.get("orders",first).get("creditRefundEligible"),true);
        denied(()->run(()->refunds.refund(first,"local refund verification","test-credit-refund","9.99")));
        denied(()->run(()->refunds.refund(first,"local refund verification","test-credit-refund",null)));
        refund(first);refund(first);moneyEq(credit(buyer),"500");moneyEq(mapper.selectUserById(buyer).get("balance"),"10000");eq(stock(first),1);
        eq(admin.get("orders",first).get("creditRefundEligible"),false);
        eq(db.count("SELECT COUNT(*) FROM auc_credit_tx WHERE tx_no=?","CREDIT_RETURN_"+first),1);
        eq(db.count("SELECT COUNT(*) FROM live_audit WHERE action='credit_order_refund' AND subject_id=?",first),1);
        eq(mapper.lockOrderSettlement(first).get("status"),"cancelled");eq(mapper.selectOrder(first,buyer).get("status"),"refunded");
        long shipped=goodsOrder("normal");db.update("UPDATE auc_order SET shipped_at=NOW() WHERE order_id=?",shipped);noRefund(shipped);
        long tracking=goodsOrder("normal");db.insert("INSERT INTO auc_shipment(order_id,carrier_code,carrier_name,tracking_no) VALUES(?,'test','test','test')",tracking);noRefund(tracking);
        long settled=goodsOrder("normal");db.update("UPDATE auc_order_settlement SET status='settled' WHERE order_id=?",settled);noRefund(settled);
        long wrong=goodsOrder("normal");db.update("UPDATE auc_payment SET amount=9 WHERE order_id=?",wrong);noRefund(wrong);
        long channel=goodsOrder("normal");db.update("UPDATE auc_payment SET channel='balance' WHERE order_id=?",channel);noRefund(channel);
        long multi=goodsOrder("normal");db.insert("INSERT INTO auc_payment(payment_no,order_id,user_id,channel,amount,status) VALUES(?,?,?,'gift_credit',10,'success')","TESTEXTRA"+multi,multi,buyer);noRefund(multi);
        denied(()->refund(id(r.get("orderId"))));
        long gift=order(buyer,"1","live_gift");payCredit(gift,buyerToken);denied(()->refund(gift));
        long broken=goodsOrder("normal");db.update("UPDATE auc_credit_allocation SET amount=9 WHERE order_id=?",broken);noRefund(broken);eq(mapper.selectOrder(broken,buyer).get("status"),"pending_shipment");eq(mapper.lockOrderSettlement(broken).get("status"),"pending");
        long race=goodsOrder("normal");BigDecimal prior=credit(buyer);ExecutorService pool=Executors.newFixedThreadPool(2);
        try{Future<?>a=pool.submit(()->refund(race)),b=pool.submit(()->refund(race));a.get(20,TimeUnit.SECONDS);b.get(20,TimeUnit.SECONDS);}finally{pool.shutdownNow();}
        moneyEq(credit(buyer),prior.add(new BigDecimal("10")).toPlainString());eq(stock(race),1);eq(db.count("SELECT COUNT(*) FROM live_audit WHERE action='credit_order_refund' AND subject_id=?",race),1);
        long auction=goodsOrder("auction");long aid=id(mapper.selectOrder(auction,buyer).get("auctionId"));db.update("UPDATE auc_deposit SET status='frozen' WHERE auction_id=? AND user_id=?",aid,buyer);db.update("UPDATE auc_user SET frozen_balance=frozen_balance+2 WHERE user_id=?",buyer);
        BigDecimal cash=new BigDecimal(mapper.selectUserById(buyer).get("balance").toString());refund(auction);moneyEq(mapper.selectUserById(buyer).get("balance"),cash.add(new BigDecimal("2")).toPlainString());eq(mapper.selectDeposit(aid,buyer).get("status"),"released");
        long external=goodsOrder("auction");long ea=id(mapper.selectOrder(external,buyer).get("auctionId"));long source=order(buyer,"2","live_deposit");
        db.update("UPDATE auc_deposit SET status='frozen',accepted_rules=? WHERE auction_id=? AND user_id=?","{\"depositOrderId\":"+source+"}",ea,buyer);
        db.update("INSERT INTO live_deposit_order(order_id,auction_id,user_id,amount,accepted_rules,status,request_no) VALUES(?,?,?,2,'{}','held',?)",source,ea,buyer,"CDTEST"+source);
        cash=new BigDecimal(mapper.selectUserById(buyer).get("balance").toString());refund(external);moneyEq(mapper.selectUserById(buyer).get("balance"),cash.toPlainString());
        eq(db.one("SELECT status FROM live_deposit_order WHERE order_id=?",source).get("status"),"refund_pending");
        // The same account settles a gift in place and returns an unused appraisal to its original batches.
        BigDecimal available=credit(buyer),withdrawable=new BigDecimal(mapper.selectUserById(buyer).get("balance").toString());
        long product=id(run(()->live.saveProduct(null,map("kind","gift","name","本地充值礼物","name_en","Local credit gift","price","2.00","enabled",true),"test")).get("id"));
        long giftEntry=id(apply(buyerToken,"gift",product,"2.00").get("id"));long giftOrder=id(entry(giftEntry).get("order_id"));
        payCredit(giftOrder,buyerToken);lifecycle.advance(room);lifecycle.advance(room);
        eq(entry(giftEntry).get("status"),"completed");eq(mapper.selectOrder(giftOrder,buyer).get("status"),"completed");
        moneyEq(credit(buyer),available.subtract(new BigDecimal("2")).toPlainString());moneyEq(mapper.selectUserById(buyer).get("balance"),withdrawable.toPlainString());
        eq(db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+giftOrder),1);
        Map<String,Object> detail=app.pageData("pages/product/order_detail",giftOrder,null,null,null,null,null,null,false,null,buyerToken);
        Map<String,Object> context=(Map<String,Object>)detail.get("liveContext"),receipt=(Map<String,Object>)context.get("giftReceipt");
        eq(receipt.get("orderId"),giftOrder);eq(receipt.get("entryId"),giftEntry);eq(receipt.get("roomId"),room);
        require(id(receipt.get("endedAt"))>0,"Receipt must carry delivery time");
        denied(()->app.pageData("pages/product/order_detail",giftOrder,null,null,null,null,null,null,false,null,otherToken));
        Map<String,Object> event=db.one("SELECT payload FROM live_event WHERE room_id=? AND kind='gift' ORDER BY id DESC LIMIT 1",room);
        Map<String,Object> payload=com.alibaba.fastjson2.JSON.parseObject(String.valueOf(event.get("payload")));
        eq(payload.get("orderId"),giftOrder);eq(payload.get("entryId"),giftEntry);
        long pendingAppraisal=id(apply(buyerToken,"paid",tier,"19.90").get("id"));long appraisalOrder=id(entry(pendingAppraisal).get("order_id"));
        BigDecimal beforeAppraisal=credit(buyer);payCredit(appraisalOrder,buyerToken);lifecycle.advance(room);eq(entry(pendingAppraisal).get("status"),"waiting");
        db.update("UPDATE live_entry SET refund_due=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE id=?",pendingAppraisal);lifecycle.advance(room);lifecycle.advance(room);
        eq(entry(pendingAppraisal).get("status"),"refunded");moneyEq(credit(buyer),beforeAppraisal.toPlainString());moneyEq(mapper.selectUserById(buyer).get("balance"),withdrawable.toPlainString());
        eq(db.count("SELECT COUNT(*) FROM auc_credit_tx WHERE tx_no=?","CREDIT_RETURN_"+appraisalOrder),1);
    }
}
