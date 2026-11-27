package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Non-withdrawable credit. Lock order: business order -> funding payments -> account -> batches.
 * Refunds reserve spendable credit before any provider I/O; uncertain results stay reserved. */
@Service
public class LiveGiftWallet {
    public static final String ORDER_TYPE="live_gift_recharge", CHANNEL="gift_credit", RULES_VERSION="credit-20261112-2";
    public static final String RULES="充值余额仅用于商城消费和直播送礼，不可提现，不与账户余额混合扣款。充值成功不自动购买礼物。未消费本金可申请按原支付渠道退回，本站不收取退款手续费，退款处理中该金额被冻结；实际到账时间以支付渠道为准，原付款超过3个月请联系客服处理。充值活动按下单时的档位赠送，赠额独立记账且不可退现。消费先扣本金，再扣赠额。退回本金时按累计退回本金占原充值本金比例收回对应赠额（累计应收回额向上取整到分）；未使用赠额直接收回，已使用赠额从实际退款中抵扣，不属于手续费。提交退款前展示明细，消费订单退款按原批次恢复资金属性。";
    @Autowired LiveStore db;
    @Autowired AuctionMapper orders;
    @Autowired LiveAgreements agreements;
    @Autowired ShouqianbaConfiguration sqbConfig;
    @Autowired ShouqianbaGateway sqb;
    @Autowired PlatformTransactionManager transactions;
    @Autowired(required=false) PayPalCreditRefunds paypal;
    private static BigDecimal money(Object v){try{return new BigDecimal(String.valueOf(v)).setScale(2,RoundingMode.UNNECESSARY);}catch(RuntimeException e){throw new com.ruoyi.common.exception.ServiceException("金额格式错误，最多两位小数");}}
    private static String key(Object v){String k=text(v,64,true);require(k.matches("[A-Za-z0-9_-]{16,64}"),"请求编号无效");return k;}
    private <T>T tx(java.util.function.Supplier<T> task){return new TransactionTemplate(transactions).execute(s->task.get());}
    public boolean storageReady(){return db.count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('auc_credit_account','auc_credit_recharge','auc_credit_allocation','auc_credit_tx','auc_credit_refund','auc_credit_bonus','auc_credit_bonus_allocation','auc_credit_bonus_refund')")==8;}
    private CreditBonusLedger bonus(){return new CreditBonusLedger(db);}
    private void available(){require(storageReady(),"充值余额暂未开放，请稍后再试");}
    private Map<String,Object> account(long uid){
        // INSERT IGNORE takes a shared duplicate-key lock which can deadlock when
        // concurrent payments both upgrade to FOR UPDATE. The no-op upsert takes
        // the exclusive account lock directly, including first-account creation.
        db.update("INSERT INTO auc_credit_account(user_id) VALUES(?) ON DUPLICATE KEY UPDATE user_id=VALUES(user_id)",uid);
        return db.one("SELECT * FROM auc_credit_account WHERE user_id=? FOR UPDATE",uid);
    }
    private BigDecimal change(long uid,BigDecimal delta,String no,String type,Long oid,Long rid,String remark){
        Map<String,Object>a=account(uid);BigDecimal after=money(a.get("balance")).add(delta);
        require(after.signum()>=0&&after.compareTo(new BigDecimal("99999999999999.99"))<=0,"充值余额不足或超出范围");
        require(db.update("UPDATE auc_credit_account SET balance=?,version=version+1 WHERE user_id=? AND version=?",after,uid,a.get("version"))==1,"充值余额状态变化，请重试");
        db.update("INSERT INTO auc_credit_tx(tx_no,user_id,tx_type,direction,amount,balance_after,order_id,recharge_id,remark) VALUES(?,?,?,?,?,?,?,?,?)",no,uid,type,delta.signum()<0?"expense":"income",delta.abs(),after,oid,rid,remark);return after;
    }
    public Map<String,Object> read(long uid){
        available();Map<String,Object>a=db.one("SELECT balance FROM auc_credit_account WHERE user_id=?",uid);
        BigDecimal total=a==null?BigDecimal.ZERO:money(a.get("balance"));

        List<Map<String,Object>> rows=db.list("SELECT r.id,r.order_id orderId,r.room_id roomId,r.amount,r.remaining_amount remainingAmount,r.refunding_amount refundingAmount,r.refunded_amount refundedAmount,CASE WHEN r.status='pending_payment' THEN o.status ELSE r.status END status,r.created_at createdAt,r.credited_at creditedAt,CASE WHEN r.status='credited' AND r.remaining_amount>0 AND r.refunding_amount=0 AND r.credited_at>DATE_SUB(NOW(),INTERVAL 3 MONTH) THEN 1 ELSE 0 END canRefund FROM auc_credit_recharge r JOIN auc_order o ON o.order_id=r.order_id WHERE r.user_id=? ORDER BY r.id DESC LIMIT 100",uid);
        Set<String> funding=new HashSet<>();
        for(Map<String,Object>p:db.list("SELECT p.payment_no FROM auc_sqb_payment p JOIN auc_credit_recharge r ON r.payment_no=p.payment_no WHERE r.user_id=? AND p.status='completed'",uid))funding.add(String.valueOf(p.get("payment_no")));
        if(paypal!=null)funding.addAll(paypal.funding(uid,false));
        BigDecimal usable=BigDecimal.ZERO;
        for(Map<String,Object>batch:db.list("SELECT r.payment_no,r.remaining_amount+COALESCE(b.remaining_amount,0) usable FROM auc_credit_recharge r LEFT JOIN auc_credit_bonus b ON b.recharge_id=r.id WHERE r.user_id=?",uid))if(funding.contains(String.valueOf(batch.get("payment_no"))))usable=usable.add(money(batch.get("usable")));
        usable=usable.min(total);
        for(Map<String,Object> row:rows){
            Map<String,Object> batch=db.one("SELECT * FROM auc_credit_recharge WHERE id=?",row.get("id"));
            String no=String.valueOf(batch.get("payment_no"));Map<String,Object>pp=paypal==null?null:paypal.payment(no,false);
            Map<String,Object>sq=db.one("SELECT status FROM auc_sqb_payment WHERE payment_no=?",no);
            row.put("paymentStatus",pp!=null?pp.get("status"):sq==null?null:sq.get("status"));
            row.put("channel",pp!=null?"paypal":"shouqianba");
            boolean allowed=funding.contains(no);
            row.put("lastError","credited".equals(row.get("status"))&&!allowed?"付款或退款状态需核对，该笔剩余余额暂不可消费或退款，请联系客服":"");
            row.put("canRefund",yes(row.get("canRefund"))&&allowed&&(pp!=null?paypal.channelReady(pp):sqbConfig.credentialsReady()));
            Map<String,Object>quote=bonus().quote(batch,money(row.get("remainingAmount")));
            if(pp!=null&&paypal.storageReady())quote.putAll(paypal.quote(batch,money(quote.get("amount"))));
            row.put("refundQuote",quote);
            row.put("bonus",db.one("SELECT amount,remaining_amount remainingAmount,revoked_amount revokedAmount FROM auc_credit_bonus WHERE recharge_id=?",row.get("id")));
        }
        Map<String,Object> promo=bonus().campaign();
        return map("balance",usable,"totalBalance",total,"frozenBalance",total.subtract(usable),"message",total.compareTo(usable)>0?"部分充值款项正在核查，暂不可使用，请联系客服":"","rulesVersion",RULES_VERSION,"rules",RULES,"campaign",map("enabled",promo.get("bonusEnabled"),"revision",promo.get("revision"),"tiers",promo.get("bonusTiers")),"recharges",rows,"refunds",db.list("SELECT f.id,f.recharge_id rechargeId,f.amount,COALESCE(b.principal_amount,f.amount) principalAmount,COALESCE(b.bonus_reclaimed,0) bonusReclaimed,COALESCE(b.bonus_deducted,0) bonusDeducted,f.status,f.last_error lastError,f.created_at createdAt,f.completed_at completedAt FROM auc_credit_refund f LEFT JOIN auc_credit_bonus_refund b ON b.refund_id=f.id WHERE f.user_id=? ORDER BY f.id DESC LIMIT 100",uid),"transactions",db.list("SELECT tx_type type,direction,amount,balance_after balanceAfter,order_id orderId,recharge_id rechargeId,remark,created_at createdAt FROM auc_credit_tx WHERE user_id=? ORDER BY id DESC LIMIT 100",uid));
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> create(long uid,Map<String,Object>b){
        available();require(sqbConfig.ready()||(paypal!=null&&paypal.ready()),"充值付款暂不可用，请稍后再试");
        BigDecimal amount=money(b.get("amount"));require(amount.compareTo(BigDecimal.ONE)>=0&&amount.compareTo(new BigDecimal("5000.00"))<=0,"单笔充值金额为1至5000元");
        String request=key(b.get("requestKey"));Long room=b.get("roomId")==null?null:id(b.get("roomId"));
        if(room!=null)require(db.count("SELECT COUNT(*) FROM live_room WHERE id=? AND status IN ('preview','live','ended')",room)==1,"直播间不存在");
        require(db.count("SELECT COUNT(*) FROM live_verification v JOIN live_age_check a ON a.user_id=v.user_id WHERE v.user_id=? AND v.status='approved' AND a.adult=1",uid)==1,"充值前请完成实名核验，并确认已年满18周岁");
        require(Boolean.TRUE.equals(b.get("accepted"))&&RULES_VERSION.equals(b.get("rulesVersion")),"请阅读并同意当前充值及退款规则");
        agreements.accept(uid,"appraisal",b.get("termsVersion"),true);
        account(uid);
        Map<String,Object> prior=db.one("SELECT * FROM auc_credit_recharge WHERE user_id=? AND request_key=? FOR UPDATE",uid,request);
        if(prior!=null){require(money(prior.get("amount")).compareTo(amount)==0&&Objects.equals(prior.get("room_id")==null?null:id(prior.get("room_id")),room),"请求编号已用于另一笔充值");return created(prior);}
        Map<String,Object> promotion=bonus().snapshot(amount,b);
        Map<String,Object> o=map("orderNo","CR"+UUID.randomUUID().toString().replace("-",""),"userId",uid,"merchantId",PlatformShop.merchantId(orders),"orderType",ORDER_TYPE,"status","pending_payment","goodsAmount",amount,"freightAmount",BigDecimal.ZERO,"discountAmount",BigDecimal.ZERO,"payAmount",amount,"addressSnapshot","{}","buyerRemark","充值余额 / "+RULES_VERSION);
        orders.insertOrder(o); // No merchant settlement: revenue is recognized only when credit is consumed.
        orders.insertOrderItem(map("orderId",o.get("orderId"),"goodsId",0L,"skuId",0L,"title","充值余额","image","","price",amount,"quantity",1,"totalAmount",amount,"specText","仅消费/送礼，不可提现","termsConfirmed",1,"tradeTerms",JSON.toJSONString(map("rulesVersion",RULES_VERSION,"rules",RULES,"promotion",promotion))));
        long rid=db.insert("INSERT INTO auc_credit_recharge(user_id,request_key,order_id,room_id,amount,terms_version,rules_version,rules_snapshot) VALUES(?,?,?,?,?,?,?,?)",uid,request,o.get("orderId"),room,amount,b.get("termsVersion"),RULES_VERSION,RULES);
        bonus().record(rid,promotion);
        return created(db.one("SELECT * FROM auc_credit_recharge WHERE id=?",rid));
    }
    private Map<String,Object> created(Map<String,Object> r){Object status=r.get("status");if("pending_payment".equals(status)){Map<String,Object>o=orders.selectOrder(id(r.get("order_id")),id(r.get("user_id")));if(o!=null)status=o.get("status");}return map("id",r.get("id"),"orderId",r.get("order_id"),"roomId",r.get("room_id"),"amount",r.get("amount"),"status",status);}

    /** Called inside the already verified SQB callback transaction, after its order/payment writes. */
    public void creditConfirmed(Map<String,Object> order,String paymentNo){
        if(!ORDER_TYPE.equals(order.get("orderType")))return;available();long oid=id(order.get("orderId")),uid=id(order.get("userId"));account(uid);
        Map<String,Object> r=db.one("SELECT * FROM auc_credit_recharge WHERE order_id=? AND user_id=? FOR UPDATE",oid,uid);
        require(r!=null,"充值批次不存在，请核对收款");
        if(!"pending_payment".equals(r.get("status"))){require(paymentNo.equals(r.get("payment_no")),"充值支付关联不一致");return;}
        Map<String,Object> p=db.one("SELECT * FROM auc_payment WHERE payment_no=? AND order_id=? AND user_id=? AND status='success' AND channel IN ('shouqianba','paypal')",paymentNo,oid,uid);
        require(p!=null&&money(p.get("amount")).compareTo(money(r.get("amount")))==0&&money(order.get("payAmount")).compareTo(money(r.get("amount")))==0,"充值金额不一致");
        require(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=? AND status='success'",oid)==1,"充值有重复收款，需核对");
        require(db.update("UPDATE auc_order SET status='completed',completed_at=NOW(),version=version+1 WHERE order_id=? AND user_id=? AND order_type=? AND status='pending_shipment'",oid,uid,ORDER_TYPE)==1,"充值订单状态不一致");
        change(uid,money(r.get("amount")),"CREDIT_"+oid,"recharge",oid,id(r.get("id")),"paypal".equals(p.get("channel"))?"PayPal 充值到账":"收钱吧充值到账");
        BigDecimal gift=bonus().credit(id(r.get("id")));
        if(gift.signum()>0)change(uid,gift,"CREDIT_BONUS_"+oid,"recharge_bonus",oid,id(r.get("id")),"充值活动赠额，不可退现");
        db.update("UPDATE auc_credit_recharge SET status='credited',remaining_amount=amount,payment_no=?,credited_at=NOW() WHERE id=?",paymentNo,r.get("id"));
    }
    /** Caller already locks the order. No mixed payment and no conversion to withdrawable income. */
    public BigDecimal spend(Map<String,Object> order){
        available();require(Arrays.asList("normal","auction","live_gift","live_appraisal",LiveGiftBag.ORDER_TYPE).contains(order.get("orderType")),"本订单不可使用充值余额，保证金和充值请使用原支付渠道");
        long uid=id(order.get("userId")),oid=id(order.get("orderId"));BigDecimal amount=money(order.get("payAmount"));require(amount.signum()>0,"订单金额无效");
        // Lock funding payments before the wallet account, in the same order as
        // reconciliation/refunds. A nested non-locking EXISTS after the account
        // lock could use an older REPEATABLE READ snapshot and miss a review hold.
        List<String> funding=new ArrayList<>();
        for(Map<String,Object>p:db.list("SELECT p.payment_no,p.status FROM auc_sqb_payment p WHERE p.user_id=? AND EXISTS (SELECT 1 FROM auc_credit_recharge r WHERE r.payment_no=p.payment_no AND r.user_id=?) ORDER BY p.payment_no FOR UPDATE",uid,uid))
            if("completed".equals(p.get("status")))funding.add(String.valueOf(p.get("payment_no")));
        if(paypal!=null)funding.addAll(paypal.funding(uid,true));
        Map<String,Object>a=account(uid);require(money(a.get("balance")).compareTo(amount)>=0,"充值余额不足，请充值或选择其他付款方式");
        require(db.count("SELECT COUNT(*) FROM auc_credit_allocation WHERE order_id=?",oid)==0&&db.count("SELECT COUNT(*) FROM auc_credit_bonus_allocation WHERE order_id=?",oid)==0,"本订单充值余额已扣款，请查询订单状态");
        require(!funding.isEmpty(),"充值款项正在核查或更新，请稍后重试或联系客服");
        List<Object>params=new ArrayList<>();params.add(uid);params.addAll(funding);
        BigDecimal left=amount;
        for(Map<String,Object> r:db.list("SELECT r.* FROM auc_credit_recharge r WHERE r.user_id=? AND r.remaining_amount>0 AND r.payment_no IN ("+String.join(",",Collections.nCopies(funding.size(),"?"))+") ORDER BY r.id FOR UPDATE",params.toArray())){
            BigDecimal use=money(r.get("remaining_amount")).min(left);if(use.signum()<=0)break;
            require(db.update("UPDATE auc_credit_recharge SET remaining_amount=remaining_amount-? WHERE id=? AND remaining_amount>=?",use,r.get("id"),use)==1,"充值批次余额变化，请重试");
            db.update("INSERT INTO auc_credit_allocation(order_id,recharge_id,user_id,amount) VALUES(?,?,?,?)",oid,r.get("id"),uid,use);left=left.subtract(use);
        }
        left=bonus().spend(uid,oid,funding,left);
        require(left.signum()==0,"充值余额与批次账本不一致，请联系客服");
        return change(uid,amount.negate(),"CREDIT_PAY_"+oid,"payment",oid,null,"充值余额支付订单");
    }
    /** Stored gifts retain the original funding hold, including later chargeback/review events. */
    public void requireOrderFunding(long oid,long uid){
        if(db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=? AND user_id=? AND channel='gift_credit' AND status='success'",oid,uid)==0)return;
        List<String> funding=new ArrayList<>();
        for(Map<String,Object> p:db.list("SELECT payment_no,status FROM auc_sqb_payment WHERE user_id=? ORDER BY payment_no FOR UPDATE",uid))if("completed".equals(p.get("status")))funding.add(String.valueOf(p.get("payment_no")));
        if(paypal!=null)funding.addAll(paypal.funding(uid,true));
        List<Map<String,Object>> allocations=db.list("SELECT r.payment_no,a.returned_amount FROM auc_credit_allocation a JOIN auc_credit_recharge r ON r.id=a.recharge_id WHERE a.order_id=? AND a.user_id=? UNION ALL SELECT r.payment_no,a.returned_amount FROM auc_credit_bonus_allocation a JOIN auc_credit_recharge r ON r.id=a.recharge_id WHERE a.order_id=? AND a.user_id=?",oid,uid,oid,uid);
        require(!allocations.isEmpty(),"原礼包充值账本缺失，请联系客服");
        for(Map<String,Object> a:allocations)require(funding.contains(String.valueOf(a.get("payment_no")))&&new BigDecimal(a.get("returned_amount").toString()).signum()==0,"原礼包充值付款正在核查或退款，暂不可送出");
    }
    /** Full service/order refund restores exactly the batches consumed by that order. */
    public void restore(long oid,long uid,BigDecimal expected,String reason){
        available();account(uid);
        if(db.one("SELECT id FROM auc_credit_tx WHERE tx_no=? FOR UPDATE","CREDIT_RETURN_"+oid)!=null)return;
        List<Map<String,Object>> allocations=db.list("SELECT * FROM auc_credit_allocation WHERE order_id=? AND user_id=? ORDER BY recharge_id FOR UPDATE",oid,uid);
        BigDecimal total=BigDecimal.ZERO;for(Map<String,Object>a:allocations)total=total.add(money(a.get("amount")).subtract(money(a.get("returned_amount"))));
        total=total.add(bonus().unreturned(uid,oid));
        require(total.compareTo(expected)==0&&total.signum()>0,"充值余额退款金额与原扣款不一致");
        for(Map<String,Object>a:allocations){BigDecimal amount=money(a.get("amount")).subtract(money(a.get("returned_amount")));
            require(db.update("UPDATE auc_credit_recharge SET remaining_amount=remaining_amount+? WHERE id=? AND user_id=? AND payment_no IS NOT NULL",amount,a.get("recharge_id"),uid)==1,"原充值批次不存在");
            db.update("UPDATE auc_credit_allocation SET returned_amount=amount WHERE order_id=? AND recharge_id=?",oid,a.get("recharge_id"));}
        bonus().restore(uid,oid);
        change(uid,total,"CREDIT_RETURN_"+oid,"refund",oid,null,reason);
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> requestRefund(long uid,long rid,Map<String,Object>b){
        available();String request=key(b.get("requestKey"));BigDecimal amount=money(b.get("amount"));require(amount.signum()>0,"退款金额必须大于0");
        Map<String,Object> r=db.one("SELECT * FROM auc_credit_recharge WHERE id=? AND user_id=?",rid,uid);require(r!=null,"充值记录不存在");
        orders.lockOrder(id(r.get("order_id")),uid);
        Map<String,Object>payment=db.one("SELECT status FROM auc_sqb_payment WHERE payment_no=? FOR UPDATE",r.get("payment_no"));
        Map<String,Object>pp=paypal==null?null:paypal.payment(String.valueOf(r.get("payment_no")),true);
        account(uid);r=db.one("SELECT * FROM auc_credit_recharge WHERE id=? FOR UPDATE",rid);
        Map<String,Object> old=db.one("SELECT f.id,f.recharge_id,f.amount,COALESCE(b.principal_amount,f.amount) principalAmount,COALESCE(b.bonus_reclaimed,0) bonusReclaimed,COALESCE(b.bonus_deducted,0) bonusDeducted,f.status FROM auc_credit_refund f LEFT JOIN auc_credit_bonus_refund b ON b.refund_id=f.id WHERE f.user_id=? AND f.request_key=? FOR UPDATE",uid,request);
        if(old!=null){require(id(old.get("recharge_id"))==rid&&money(old.get("principalAmount")).compareTo(amount)==0,"请求编号已用于另一笔退款");return old;}
        require(pp!=null?paypal.channelReady(pp):sqbConfig.credentialsReady(),"原路退款渠道暂不可用，请稍后再试");
        require("credited".equals(r.get("status"))&&(pp!=null?paypal.usable(pp):payment!=null&&"completed".equals(payment.get("status"))),"该笔充值付款正在核查，暂不能退款");
        require(r.get("payment_no")!=null&&money(r.get("remaining_amount")).compareTo(amount)>=0,"可退充值余额不足");
        require(money(r.get("refunding_amount")).signum()==0,"该笔充值已有退款处理中，请等待结果");
        require(db.count("SELECT COUNT(*) FROM auc_credit_recharge WHERE id=? AND credited_at>DATE_SUB(NOW(),INTERVAL 3 MONTH)",rid)==1,"原付款已超过3个月，请联系客服处理");
        Map<String,Object> quote=bonus().quote(r,amount,true);bonus().validateQuote(quote,b);BigDecimal net=money(quote.get("amount"));
        require(net.compareTo(money(r.get("amount")).subtract(money(r.get("refunded_amount"))).subtract(money(r.get("refunding_amount"))))<=0,"实际退款超出原实付金额，请联系客服");
        long fid=db.insert("INSERT INTO auc_credit_refund(user_id,recharge_id,request_key,amount) VALUES(?,?,?,?)",uid,rid,request,net);
        if(pp!=null)paypal.reserve(fid,r,net,quote,b);
        String no="CR"+fid;require(no.length()<=20,"退款编号超出范围");db.update("UPDATE auc_credit_refund SET request_no=? WHERE id=?",no,fid);
        db.update("UPDATE auc_credit_recharge SET remaining_amount=remaining_amount-?,refunding_amount=refunding_amount+? WHERE id=?",amount,net,rid);
        BigDecimal reclaimed=bonus().reserve(uid,rid,fid,quote);
        change(uid,amount.negate(),"CREDIT_RESERVE_"+fid,"refund_reserved",id(r.get("order_id")),rid,"未消费充值原路退款，金额已冻结");
        if(reclaimed.signum()>0)change(uid,reclaimed.negate(),"CREDIT_REVOKE_"+fid,"bonus_revoked",id(r.get("order_id")),rid,"退款收回未使用赠额");
        if(net.signum()==0)db.update("UPDATE auc_credit_refund SET status='completed',completed_at=NOW() WHERE id=?",fid);
        quote.put("id",fid);quote.put("status",net.signum()==0?"completed":"pending");return quote;
    }
    public boolean ownsRefund(String paymentNo,String totalCents,String netCents){
        if(!storageReady())return false;
        Map<String,Object> r=db.one("SELECT amount,refunding_amount,refunded_amount FROM auc_credit_recharge WHERE payment_no=?",paymentNo);if(r==null)return false;
        BigDecimal original=money(r.get("amount")),done=money(r.get("refunded_amount")),pending=money(r.get("refunding_amount"));
        if(done.add(pending).signum()<=0||!ShouqianbaProtocol.cents(original).equals(totalCents))return false;
        try {BigDecimal net=new BigDecimal(netCents).movePointLeft(2);
            // An unrelated dashboard refund must not be hidden merely because this batch
            // had an earlier legitimate partial refund. Its funds stay blocked for review.
            return net.compareTo(original.subtract(done))==0||net.compareTo(original.subtract(done).subtract(pending))==0;
        }catch(RuntimeException invalid){return false;}
    }
    @Scheduled(fixedDelay=5000,initialDelay=15000)
    public void refunds(){
        if(!storageReady())return;
        for(Map<String,Object> f:db.list("SELECT f.*,r.order_id,r.payment_no,r.amount original_amount,r.refunded_amount FROM auc_credit_refund f JOIN auc_credit_recharge r ON r.id=f.recharge_id WHERE f.status='pending' AND (f.lease_until IS NULL OR f.lease_until<NOW()) AND (f.next_attempt IS NULL OR f.next_attempt<NOW()) ORDER BY f.id LIMIT 20")){
            long fid=id(f.get("id"));if(db.update("UPDATE auc_credit_refund SET lease_until=DATE_ADD(NOW(),INTERVAL 60 SECOND),attempts=attempts+1 WHERE id=? AND status='pending' AND (lease_until IS NULL OR lease_until<NOW())",fid)!=1)continue;
            if(paypal!=null&&paypal.isRecharge(String.valueOf(f.get("payment_no")))&&paypal.payment(String.valueOf(f.get("payment_no")),false)!=null){paypal.process(f,this::completeRefund);continue;}
            try {
                require(sqbConfig.credentialsReady(),"原路退款渠道暂不可用");
                Map<String,Object> p=db.one("SELECT * FROM auc_sqb_payment WHERE payment_no=?",f.get("payment_no"));require(p!=null,"原充值支付记录不存在");
                boolean done=sqb.refundAmount(String.valueOf(f.get("payment_no")),String.valueOf(p.get("expected_terminal_sn")),String.valueOf(p.get("provider_trade_no")),money(f.get("original_amount")),money(f.get("amount")),String.valueOf(f.get("request_no")),money(f.get("original_amount")).subtract(money(f.get("refunded_amount"))));
                if(done){
                    // Exact-request confirmation is necessary but does not detect a second,
                    // unrelated refund made in the provider dashboard. Reconcile the total too.
                    ShouqianbaGateway.Trade trade=sqb.query(String.valueOf(f.get("payment_no")),String.valueOf(p.get("expected_terminal_sn")));
                    tx(()->{confirmProviderRefund(fid,trade);return null;});
                }else retry(fid,"支付渠道正在处理退款");
            }catch(ShouqianbaGateway.RefundReconciliationException e){tx(()->{freezeRefund(fid);return null;});}
            catch(RuntimeException e){retry(fid,"原路退款结果待确认，金额保持冻结，请勿重复申请");}
        }
    }
    private void retry(long fid,String message){db.update("UPDATE auc_credit_refund SET lease_until=NULL,next_attempt=DATE_ADD(NOW(),INTERVAL 30 SECOND),last_error=? WHERE id=? AND status='pending'",message,fid);}
    void freezeRefund(long fid){
        Map<String,Object>f=db.one("SELECT f.*,r.order_id,r.payment_no FROM auc_credit_refund f JOIN auc_credit_recharge r ON r.id=f.recharge_id WHERE f.id=?",fid);require(f!=null,"退款记录不存在");
        long uid=id(f.get("user_id"));orders.lockOrder(id(f.get("order_id")),uid);
        db.one("SELECT payment_no FROM auc_sqb_payment WHERE payment_no=? FOR UPDATE",f.get("payment_no"));account(uid);
        Map<String,Object>current=db.one("SELECT status FROM auc_credit_refund WHERE id=? FOR UPDATE",fid);if("completed".equals(current.get("status")))return;
        db.update("UPDATE auc_sqb_payment SET status='review',last_error='充值退款累计金额不一致，需人工核对' WHERE payment_no=?",f.get("payment_no"));
        retry(fid,"支付渠道退款累计金额不一致，请联系客服核查，剩余余额已暂停使用");
    }
    void confirmProviderRefund(long fid,ShouqianbaGateway.Trade trade){
        Map<String,Object>f=db.one("SELECT f.*,r.order_id,r.payment_no FROM auc_credit_refund f JOIN auc_credit_recharge r ON r.id=f.recharge_id WHERE f.id=?",fid);require(f!=null,"退款记录不存在");
        long uid=id(f.get("user_id"));orders.lockOrder(id(f.get("order_id")),uid);
        Map<String,Object>p=db.one("SELECT * FROM auc_sqb_payment WHERE payment_no=? FOR UPDATE",f.get("payment_no"));account(uid);
        // A second worker may finish while this worker is awaiting the gateway.
        // Re-read under the accounting locks before interpreting its older query.
        f=db.one("SELECT * FROM auc_credit_refund WHERE id=? FOR UPDATE",fid);if("completed".equals(f.get("status")))return;
        Map<String,Object>batch=db.one("SELECT * FROM auc_credit_recharge WHERE id=? FOR UPDATE",f.get("recharge_id"));
        BigDecimal expected=money(batch.get("amount")).subtract(money(batch.get("refunded_amount"))).subtract(money(f.get("amount")));
        boolean matches=p!=null&&String.valueOf(batch.get("payment_no")).equals(trade.paymentNo)&&String.valueOf(p.get("provider_trade_no")).equals(trade.providerNo)&&ShouqianbaProtocol.cents(money(batch.get("amount"))).equals(trade.amount)&&expected.movePointRight(2).toBigIntegerExact().toString().equals(trade.netAmount)&&Arrays.asList("REFUNDED","PARTIAL_REFUNDED").contains(trade.status);
        if(matches){completeRefund(fid);return;}
        freezeRefund(fid);
    }
    void completeRefund(long fid){
        Map<String,Object> f=db.one("SELECT f.*,r.order_id FROM auc_credit_refund f JOIN auc_credit_recharge r ON r.id=f.recharge_id WHERE f.id=?",fid);require(f!=null,"退款记录不存在");
        orders.lockOrder(id(f.get("order_id")),id(f.get("user_id")));account(id(f.get("user_id")));
        f=db.one("SELECT * FROM auc_credit_refund WHERE id=? FOR UPDATE",fid);if("completed".equals(f.get("status")))return;
        require("pending".equals(f.get("status")),"退款状态不一致");BigDecimal amount=money(f.get("amount"));
        require(db.update("UPDATE auc_credit_recharge SET refunding_amount=refunding_amount-?,refunded_amount=refunded_amount+? WHERE id=? AND user_id=? AND refunding_amount>=?",amount,amount,f.get("recharge_id"),f.get("user_id"),amount)==1,"退款冻结账本不一致");
        db.update("UPDATE auc_credit_refund SET status='completed',completed_at=NOW(),lease_until=NULL,last_error=NULL WHERE id=?",fid);
        // The reserve already removed spendable money; completion must never debit it again.
        Map<String,Object> r=db.one("SELECT * FROM auc_credit_recharge WHERE id=?",f.get("recharge_id"));
        if(money(r.get("amount")).compareTo(money(r.get("refunded_amount")))==0){
            db.update("UPDATE auc_credit_recharge SET status='refunded' WHERE id=?",r.get("id"));
            db.update("UPDATE auc_order SET status='refunded',version=version+1 WHERE order_id=? AND order_type=? AND status='completed'",r.get("order_id"),ORDER_TYPE);
            db.update("UPDATE auc_payment SET status='refunded' WHERE payment_no=? AND status='success'",r.get("payment_no"));
            db.update("UPDATE auc_sqb_payment SET status='refunded',active_order_id=NULL,last_error=NULL WHERE payment_no=?",r.get("payment_no"));
            db.update("UPDATE auc_paypal_payment SET status='refunded',active_order_id=NULL,refunded_at=NOW(),lease_until=NULL,last_error=NULL WHERE payment_no=? AND status='completed'",r.get("payment_no"));
        }
    }
}
