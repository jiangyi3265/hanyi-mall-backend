package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.BusinessFees;
import com.ruoyi.auction.service.OrderSettlement;
import static com.ruoyi.auction.live.LiveRules.*;

/** Net service income is isolated from ordinary balances and prepaid consumer credit.
 * Every mutation shares the caller's order/withdrawal transaction. */
public final class LiveIncome {
    private final LiveStore db;
    public LiveIncome(LiveStore db) { this.db=Objects.requireNonNull(db); }
    private static BigDecimal money(Object v) { return new BigDecimal(String.valueOf(v)); }
    public void snapshot(Map<String,Object> order,long eid,long rid,String kind) {
        String key= "gift".equals(kind)?"giftCommissionRate":"image".equals(kind)?"imageCommissionRate":"liveCommissionRate";
        require(Arrays.asList("gift","image","paid").contains(kind),"服务收入类型无效");
        Map<String,Object> owner="image".equals(kind)
            ?db.one("SELECT expert_user_id AS uid FROM live_image_appraisal WHERE entry_id=?",eid)
            :db.one("SELECT host_user_id AS uid FROM live_room WHERE id=?",rid);
        require(owner!=null&&owner.get("uid")!=null,"服务收款人尚未绑定");
        long uid=id(owner.get("uid"));
        require(db.count("SELECT COUNT(*) FROM auc_user WHERE user_id=? AND status=1",uid)==1,"服务收款账户不可用");
        CommerceFeatureConfig config=new CommerceFeatureConfig();config.db=db;Map<String,Object> c=config.read();
        BigDecimal gross=money(order.get("payAmount")),rate=money(c.get(key));
        BigDecimal fee=gross.multiply(rate).divide(new BigDecimal("100"),2,RoundingMode.HALF_UP),net=gross.subtract(fee);
        db.update("INSERT INTO auc_order_settlement(order_id,order_no,merchant_id,seller_user_id,order_type,gross_amount,freight_amount,commission_base,commission_rate,commission_amount,net_amount) VALUES(?,?,?,?,?,?,0,?,?,?,?)",
            order.get("orderId"),order.get("orderNo"),order.get("merchantId"),uid,order.get("orderType"),gross,gross,rate,fee,net);
        db.update("INSERT INTO live_income_order(order_id,entry_id,user_id,kind,config_revision) VALUES(?,?,?,?,?)",order.get("orderId"),eid,uid,kind,c.get("revision"));
    }
    public void receive(AuctionMapper mapper,Map<String,Object> order) {
        long oid=id(order.get("orderId"));
        Map<String,Object> marker=db.one("SELECT user_id FROM live_income_order WHERE order_id=?",oid);
        if(marker==null){OrderSettlement.receive(mapper,order);return;}
        OrderSettlement.receive(mapper,order,s->{
            long uid=id(marker.get("user_id"));require(uid==id(s.get("sellerUserId")),"服务收款人不一致");
            account(uid,true);BigDecimal net=money(s.get("netAmount"));
            require(db.update("UPDATE live_income_account SET available=available+? WHERE user_id=? AND available+?<=999999999999.99",net,uid,net)==1,"服务收入余额超出范围");
            ledger("SETTLE_"+oid,uid,net,"服务订单 "+s.get("orderNo")+"：实收"+s.get("grossAmount")+"，佣金"+s.get("commissionAmount")+"，净入账"+net);
        });
    }
    private Map<String,Object> account(long uid,boolean lock) {
        // Duplicate-key UPDATE takes an exclusive lock immediately. INSERT IGNORE
        // would let concurrent callers hold shared locks before both try to upgrade.
        if(lock)db.update("INSERT INTO live_income_account(user_id) VALUES(?) ON DUPLICATE KEY UPDATE user_id=user_id",uid);
        Map<String,Object> a=db.one("SELECT available,frozen FROM live_income_account WHERE user_id=?"+(lock?" FOR UPDATE":""),uid);
        return a==null?map("available",BigDecimal.ZERO,"frozen",BigDecimal.ZERO):a;
    }
    public Map<String,Object> summary(long uid) {
        Map<String,Object> a=account(uid,false);
        a.put("items",db.list("SELECT tx_key AS id,remark AS title,amount AS price,balance_after AS balanceAfter,created_at AS createdAt,DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s') AS meta FROM live_income_ledger WHERE user_id=? ORDER BY created_at DESC,tx_key DESC LIMIT 100",uid));
        return a;
    }
    public Map<String,Object> balance(long uid) { return account(uid,false); }
    public static Map<String,Object> quote(Object value) {
        BigDecimal amount=BusinessFees.amount(value);
        return map("amount",amount,"feeRate",new BigDecimal("0.00"),"feeAmount",new BigDecimal("0.00"),"netAmount",amount);
    }
    public void freeze(long uid,long wid,BigDecimal amount) {
        account(uid,true);
        require(db.update("UPDATE live_income_account SET available=available-?,frozen=frozen+? WHERE user_id=? AND available>=? AND frozen+?<=999999999999.99",amount,amount,uid,amount,amount)==1,"直播服务可提现收入不足");
        db.update("INSERT INTO live_income_withdrawal(withdrawal_id,user_id,amount) VALUES(?,?,?)",wid,uid,amount);
        ledger("WITHDRAW_"+wid,uid,amount.negate(),"直播服务净收入提现 #"+wid+"，不再扣手续费");
    }
    /** Returns false only for an ordinary withdrawal. Guards duplicate review actions with row locks. */
    public boolean finish(long wid,boolean paid) {
        Map<String,Object> w=db.one("SELECT * FROM live_income_withdrawal WHERE withdrawal_id=? FOR UPDATE",wid);
        if(w==null)return false;
        require("frozen".equals(w.get("state")),"提现已处理，请刷新");
        long uid=id(w.get("user_id"));BigDecimal amount=money(w.get("amount"));account(uid,true);
        String sql=paid?"UPDATE live_income_account SET frozen=frozen-? WHERE user_id=? AND frozen>=?":"UPDATE live_income_account SET available=available+?,frozen=frozen-? WHERE user_id=? AND frozen>=? AND available+?<=999999999999.99";
        int changed=paid?db.update(sql,amount,uid,amount):db.update(sql,amount,amount,uid,amount,amount);
        require(changed==1,"直播服务冻结收入异常，操作已回滚");
        db.update("UPDATE live_income_withdrawal SET state=? WHERE withdrawal_id=?",paid?"paid":"released",wid);
        ledger((paid?"PAID_":"RELEASE_")+wid,uid,paid?BigDecimal.ZERO:amount,paid?"提现已打款 #"+wid:"提现驳回，净收入全额退回 #"+wid);
        return true;
    }
    private void ledger(String key,long uid,BigDecimal amount,String remark) {
        db.update("INSERT INTO live_income_ledger(tx_key,user_id,amount,balance_after,remark) SELECT ?,user_id,?,available,? FROM live_income_account WHERE user_id=?",key,amount,remark,uid);
    }
}
