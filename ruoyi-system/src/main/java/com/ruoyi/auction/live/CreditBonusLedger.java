package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import com.ruoyi.common.exception.ServiceException;
import static com.ruoyi.auction.live.LiveRules.*;

/** Accessed within the wallet transaction, after its account lock. A bonus is never cash. */
final class CreditBonusLedger {
    private final LiveStore db;
    CreditBonusLedger(LiveStore db){this.db=db;}
    private static BigDecimal money(Object v){return v==null?new BigDecimal("0.00"):new BigDecimal(v.toString()).setScale(2,RoundingMode.UNNECESSARY);}
    Map<String,Object> campaign(){CommerceFeatureConfig config=new CommerceFeatureConfig();config.db=db;return config.read();}
    Map<String,Object> snapshot(BigDecimal amount,Map<String,Object> request){
        // Lock current revision rather than using an earlier REPEATABLE READ snapshot.
        CommerceFeatureConfig feature=new CommerceFeatureConfig();feature.db=db;
        Map<String,Object> config=feature.read(true);BigDecimal bonus=BigDecimal.ZERO;
        if(yes(config.get("bonusEnabled")))for(Object item:(List<?>)config.get("bonusTiers")){
            Map<?,?> tier=(Map<?,?>)item;if(money(tier.get("amount")).compareTo(amount)==0)bonus=money(tier.get("bonus"));
        }
        BigDecimal displayed=money(request.get("bonusAmount"));
        if(bonus.compareTo(displayed)!=0)throw new ServiceException("充值赠送活动已变更，请刷新后重新确认",40914);
        if(bonus.signum()>0&&(request.get("bonusRevision")==null||!String.valueOf(config.get("revision")).equals(String.valueOf(request.get("bonusRevision")))))throw new ServiceException("充值赠送活动已变更，请刷新后重新确认",40914);
        return map("amount",bonus,"revision",config.get("revision"));
    }
    void record(long rid,Map<String,Object> snapshot){db.update("INSERT INTO auc_credit_bonus(recharge_id,amount,config_revision) VALUES(?,?,?)",rid,snapshot.get("amount"),snapshot.get("revision"));}
    BigDecimal credit(long rid){Map<String,Object>b=db.one("SELECT * FROM auc_credit_bonus WHERE recharge_id=? FOR UPDATE",rid);if(b==null)return BigDecimal.ZERO;require(money(b.get("remaining_amount")).signum()==0,"赠额已入账，请核对");db.update("UPDATE auc_credit_bonus SET remaining_amount=amount WHERE recharge_id=?",rid);return money(b.get("amount"));}
    BigDecimal spend(long uid,long oid,List<String> funding,BigDecimal left){
        if(left.signum()==0)return left;
        List<Object>params=new ArrayList<>();params.add(uid);params.addAll(funding);
        for(Map<String,Object>b:db.list("SELECT b.* FROM auc_credit_bonus b JOIN auc_credit_recharge r ON r.id=b.recharge_id WHERE r.user_id=? AND b.remaining_amount>0 AND r.payment_no IN ("+String.join(",",Collections.nCopies(funding.size(),"?"))+") ORDER BY b.recharge_id FOR UPDATE",params.toArray())){
            BigDecimal use=money(b.get("remaining_amount")).min(left);if(use.signum()==0)break;
            require(db.update("UPDATE auc_credit_bonus SET remaining_amount=remaining_amount-? WHERE recharge_id=? AND remaining_amount>=?",use,b.get("recharge_id"),use)==1,"赠送余额变化，请重试");
            db.update("INSERT INTO auc_credit_bonus_allocation(order_id,recharge_id,user_id,amount) VALUES(?,?,?,?)",oid,b.get("recharge_id"),uid,use);left=left.subtract(use);
        }return left;
    }
    BigDecimal unreturned(long uid,long oid){BigDecimal total=BigDecimal.ZERO;for(Map<String,Object>a:db.list("SELECT amount,returned_amount FROM auc_credit_bonus_allocation WHERE user_id=? AND order_id=? ORDER BY recharge_id FOR UPDATE",uid,oid))total=total.add(money(a.get("amount")).subtract(money(a.get("returned_amount"))));return total;}
    void restore(long uid,long oid){
        for(Map<String,Object>a:db.list("SELECT * FROM auc_credit_bonus_allocation WHERE user_id=? AND order_id=? ORDER BY recharge_id FOR UPDATE",uid,oid)){
            BigDecimal outstanding=money(a.get("amount")).subtract(money(a.get("returned_amount")));
            BigDecimal converted=money(a.get("converted_amount")).subtract(money(a.get("converted_returned_amount")));
            require(outstanding.compareTo(converted)>=0,"赠额返还账本不一致");
            // A consumed bonus previously deducted from a cash refund is now customer-funded.
            // Restore that part as principal, and the rest as non-refundable bonus.
            db.update("UPDATE auc_credit_recharge SET remaining_amount=remaining_amount+? WHERE id=? AND user_id=?",converted,a.get("recharge_id"),uid);
            require(db.update("UPDATE auc_credit_bonus SET remaining_amount=remaining_amount+? WHERE recharge_id=? AND remaining_amount+?<=amount-revoked_amount",outstanding.subtract(converted),a.get("recharge_id"),outstanding.subtract(converted))==1,"赠额返还超出原赠送额度");
            db.update("UPDATE auc_credit_bonus_allocation SET returned_amount=amount,converted_returned_amount=converted_amount WHERE order_id=? AND recharge_id=?",oid,a.get("recharge_id"));
        }
    }
    Map<String,Object> quote(Map<String,Object> recharge,BigDecimal gross){return quote(recharge,gross,false);}
    Map<String,Object> quote(Map<String,Object> recharge,BigDecimal gross,boolean lock){
        Map<String,Object>b=db.one("SELECT * FROM auc_credit_bonus WHERE recharge_id=?"+(lock?" FOR UPDATE":""),recharge.get("id"));
        BigDecimal reclaim=BigDecimal.ZERO,unused=BigDecimal.ZERO;
        if(b!=null&&gross.signum()>0){
            BigDecimal original=money(recharge.get("amount")),cumulative=money(b.get("refund_principal")).add(gross).min(original);
            BigDecimal target=money(b.get("amount")).multiply(cumulative).divide(original,2,RoundingMode.UP);
            reclaim=target.subtract(money(b.get("revoked_amount"))).max(BigDecimal.ZERO);
            unused=money(b.get("remaining_amount")).min(reclaim);
        }
        BigDecimal deducted=reclaim.subtract(unused),net=gross.subtract(deducted);
        require(net.signum()>=0,"活动退款金额需要核对，请联系客服");
        return map("principalAmount",gross,"bonusReclaimed",reclaim,"bonusDeducted",deducted,"amount",net);
    }
    void validateQuote(Map<String,Object> q,Map<String,Object> request){
        if(money(q.get("bonusReclaimed")).signum()==0&&request.get("refundQuote")==null)return;
        if(!(request.get("refundQuote") instanceof Map))throw new ServiceException("请先查看活动退款明细并确认实际退回金额",40915);
        Map<?,?> shown=(Map<?,?>)request.get("refundQuote");
        for(String field:Arrays.asList("principalAmount","bonusReclaimed","bonusDeducted","amount"))if(!shown.containsKey(field)||money(shown.get(field)).compareTo(money(q.get(field)))!=0)throw new ServiceException("退款明细已变化，请刷新后重新确认",40915);
    }
    BigDecimal reserve(long uid,long rid,long fid,Map<String,Object> q){
        BigDecimal gross=money(q.get("principalAmount")),reclaim=money(q.get("bonusReclaimed")),deducted=money(q.get("bonusDeducted")),unused=reclaim.subtract(deducted);
        db.update("UPDATE auc_credit_bonus SET remaining_amount=remaining_amount-?,revoked_amount=revoked_amount+?,refund_principal=refund_principal+? WHERE recharge_id=?",unused,reclaim,gross,rid);
        BigDecimal left=deducted;
        if(left.signum()>0)for(Map<String,Object>a:db.list("SELECT * FROM auc_credit_bonus_allocation WHERE recharge_id=? AND user_id=? ORDER BY order_id FOR UPDATE",rid,uid)){
            BigDecimal available=money(a.get("amount")).subtract(money(a.get("returned_amount"))).subtract(money(a.get("converted_amount"))).add(money(a.get("converted_returned_amount")));
            BigDecimal part=available.min(left);require(part.signum()>=0,"赠额扣回账本不一致");
            if(part.signum()>0)db.update("UPDATE auc_credit_bonus_allocation SET converted_amount=converted_amount+? WHERE recharge_id=? AND order_id=?",part,rid,a.get("order_id"));left=left.subtract(part);if(left.signum()==0)break;
        }
        require(left.signum()==0,"已消费赠额与扣款记录不一致，请联系客服");
        db.update("INSERT INTO auc_credit_bonus_refund(refund_id,principal_amount,bonus_reclaimed,bonus_deducted) VALUES(?,?,?,?)",fid,gross,reclaim,deducted);return unused;
    }
}
