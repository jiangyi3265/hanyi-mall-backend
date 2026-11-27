package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Synthetic receipts against isolated MySQL; no provider requests and no real funds. */
public class CreditBonusChecks extends LiveGiftWalletChecks {
    public static void main(String[]args)throws Exception{
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        CreditBonusChecks t=new CreditBonusChecks();t.setup(args[0]);t.prepare();
        Map<String,Object> old=t.db.one("SELECT * FROM auc_feature_config WHERE id=1");
        try{t.checkBonus();}finally{t.db.update("UPDATE auc_feature_config SET payload=?,revision=?,updated_by=? WHERE id=1",old.get("payload"),old.get("revision"),old.get("updated_by"));}
        System.out.println("PASS bonus ledger: repeatable migration, campaign snapshot, explicit quote/consent, verified exact-once credit, global principal-first FIFO, separate bonus allocations, proportional cent rounding, used-bonus clawback, zero-cash refund, service-refund source restoration, full original-principal conservation and duplicate refund idempotency; no provider calls");
    }
    Map<String,Object> promo(String amount){Map<String,Object>b=body(amount);Map<String,Object>c=new CreditBonusLedger(db).campaign();BigDecimal gift=BigDecimal.ZERO;for(Object item:(List<?>)c.get("bonusTiers")){Map<?,?>tier=(Map<?,?>)item;if(new BigDecimal(tier.get("amount").toString()).compareTo(new BigDecimal(amount))==0)gift=new BigDecimal(tier.get("bonus").toString());}b.put("bonusAmount",gift);b.put("bonusRevision",c.get("revision"));return b;}
    Map<String,Object> batch(long uid,String amount){Map<String,Object>b=promo(amount);Map<String,Object>r=run(()->wallet.create(uid,b));receive(uid,r,null);return r;}
    Map<String,Object> refundBody(long rid,String gross){Map<String,Object>r=db.one("SELECT * FROM auc_credit_recharge WHERE id=?",rid);return map("amount",gross,"requestKey",UUID.randomUUID().toString(),"refundQuote",new CreditBonusLedger(db).quote(r,new BigDecimal(gross)));}
    void restoreOrder(long uid,long oid,String amount){run(()->{mapper.lockOrder(oid,uid);wallet.restore(oid,uid,new BigDecimal(amount),"test restoration");wallet.restore(oid,uid,new BigDecimal(amount),"duplicate");return null;});}
    void complete(Map<String,Object>f,long rid,String total,String net)throws Exception{String no=String.valueOf(db.one("SELECT payment_no FROM auc_credit_recharge WHERE id=?",rid).get("payment_no"));com.ruoyi.auction.service.ShouqianbaGateway.Trade p=trade(no,total,net,"0".equals(net)?"REFUNDED":"PARTIAL_REFUNDED");run(()->{wallet.confirmProviderRefund(id(f.get("id")),p);wallet.confirmProviderRefund(id(f.get("id")),p);return null;});}
    void checkBonus()throws Exception{
        String migration=Files.readString(Paths.get("deploy/database/migrations/20261112-credit-bonus.sql"));for(int n=0;n<2;n++)for(String s:migration.split(";"))if(!s.trim().isEmpty())db.jdbc.execute(s);
        CommerceFeatureConfig cfg=new CommerceFeatureConfig();cfg.db=db;Map<String,Object>c=cfg.read();c.put("bonusEnabled",true);c.put("bonusTiers",Arrays.asList(map("amount",100,"bonus",10),map("amount",50,"bonus",5),map("amount",10,"bonus",10)));run(()->cfg.save(c,"test"));adult(buyer);adult(other);
        denied(()->recharge(buyer,"100"));Map<String,Object>bad=promo("100");bad.put("bonusRevision",-1);denied(()->run(()->wallet.create(buyer,bad)));
        Map<String,Object>request=promo("100");Map<String,Object>r=run(()->wallet.create(buyer,request));long rid=id(r.get("id"));
        Map<String,Object>changed=cfg.read();changed.put("bonusEnabled",false);run(()->cfg.save(changed,"test"));eq(run(()->wallet.create(buyer,request)).get("id"),r.get("id"));receive(buyer,r,null);moneyEq(credit(buyer),"110");moneyEq(db.one("SELECT remaining_amount FROM auc_credit_bonus WHERE recharge_id=?",rid).get("remaining_amount"),"10");
        Map<String,Object>active=cfg.read();active.put("bonusEnabled",true);run(()->cfg.save(active,"test"));
        batch(buyer,"50");long split=order(buyer,"120","normal");payCredit(split,buyerToken);moneyEq(credit(buyer),"45");eq(db.count("SELECT COUNT(*) FROM auc_credit_bonus_allocation WHERE order_id=?",split),0);eq(db.count("SELECT COUNT(*) FROM auc_credit_allocation WHERE order_id=?",split),2);restoreOrder(buyer,split,"120");moneyEq(credit(buyer),"165");
        Map<String,Object>q=refundBody(rid,"100");Map<String,Object>f=run(()->wallet.requestRefund(buyer,rid,q));moneyEq(f.get("amount"),"100");moneyEq(f.get("bonusReclaimed"),"10");moneyEq(f.get("bonusDeducted"),"0");moneyEq(credit(buyer),"55");eq(run(()->wallet.requestRefund(buyer,rid,q)).get("id"),f.get("id"));complete(f,rid,"10000","0");
        // Spend bonus, refund the principal-funded order, then refund the recharge.
        Map<String,Object>b=batch(other,"100");long br=id(b.get("id"));long principal=order(other,"100","normal"),gift=order(other,"8","normal");payCredit(principal,otherToken);payCredit(gift,otherToken);eq(db.count("SELECT COUNT(*) FROM auc_credit_bonus_allocation WHERE order_id=?",gift),1);moneyEq(credit(other),"2");restoreOrder(other,principal,"100");moneyEq(credit(other),"102");
        Map<String,Object>quote=refundBody(br,"100");Map<String,Object>wrong=new HashMap<>(quote);wrong.put("refundQuote",map("principalAmount",100,"bonusReclaimed",10,"bonusDeducted",0,"amount",100));denied(()->run(()->wallet.requestRefund(other,br,wrong)));moneyEq(credit(other),"102");
        Map<String,Object>cash=run(()->wallet.requestRefund(other,br,quote));moneyEq(cash.get("amount"),"92");moneyEq(cash.get("bonusDeducted"),"8");moneyEq(credit(other),"0");complete(cash,br,"10000","800");
        restoreOrder(other,gift,"8");moneyEq(credit(other),"8");moneyEq(db.one("SELECT remaining_amount FROM auc_credit_bonus WHERE recharge_id=?",br).get("remaining_amount"),"0");moneyEq(db.one("SELECT remaining_amount FROM auc_credit_recharge WHERE id=?",br).get("remaining_amount"),"8");
        Map<String,Object>last=run(()->wallet.requestRefund(other,br,refundBody(br,"8")));moneyEq(last.get("amount"),"8");complete(last,br,"10000","0");moneyEq(credit(other),"0");moneyEq(db.one("SELECT refunded_amount FROM auc_credit_recharge WHERE id=?",br).get("refunded_amount"),"100");
        // 100% gift: all principal is retained to cover spent gift, no zero-cent API call.
        long uid=user("bonus zero refund test");String token=token(uid);adult(uid);Map<String,Object>z=batch(uid,"10");long zr=id(z.get("id"));long zp=order(uid,"10","normal"),zg=order(uid,"10","normal");payCredit(zp,token);payCredit(zg,token);restoreOrder(uid,zp,"10");Map<String,Object>zero=run(()->wallet.requestRefund(uid,zr,refundBody(zr,"10")));eq(zero.get("status"),"completed");moneyEq(zero.get("amount"),"0");moneyEq(credit(uid),"0");eq(db.count("SELECT COUNT(*) FROM auc_credit_refund WHERE id=? AND status='pending'",zero.get("id")),0);restoreOrder(uid,zg,"10");moneyEq(credit(uid),"10");Map<String,Object>zlast=run(()->wallet.requestRefund(uid,zr,refundBody(zr,"10")));moneyEq(zlast.get("amount"),"10");complete(zlast,zr,"1000","0");moneyEq(credit(uid),"0");
        // Repeated tiny refunds use cumulative rounding, not a fresh minimum fee each time.
        Map<String,Object>tiny=batch(uid,"100");long tr=id(tiny.get("id"));Map<String,Object>t1=run(()->wallet.requestRefund(uid,tr,refundBody(tr,"0.01")));moneyEq(t1.get("bonusReclaimed"),"0.01");complete(t1,tr,"10000","9999");Map<String,Object>t2=run(()->wallet.requestRefund(uid,tr,refundBody(tr,"0.01")));moneyEq(t2.get("bonusReclaimed"),"0");complete(t2,tr,"10000","9998");moneyEq(credit(uid),"109.97");
    }
}
