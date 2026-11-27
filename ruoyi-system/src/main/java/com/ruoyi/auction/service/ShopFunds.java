package com.ruoyi.auction.service;

import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.common.exception.ServiceException;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ShopFunds {
    private final LiveStore db;
    private final TransactionTemplate tx;
    public ShopFunds(LiveStore db,TransactionTemplate tx){this.db=db;this.tx=tx;}
    static void check(boolean ok,String message){if(!ok)throw new ServiceException(message);}
    static BigDecimal decimal(Object raw,int max){
        String value=String.valueOf(raw).trim();
        check(value.matches("[0-9]{1,7}([.][0-9]{1,2})?"),"金额或比例须为非负数字，最多两位小数");
        BigDecimal n=new BigDecimal(value);
        check(n.compareTo(BigDecimal.valueOf(max))<=0,"金额或比例超出范围");return n;
    }
    private Map<String,Object> merchant(long uid,boolean lock){
        return db.one("SELECT merchant_id mid,status FROM auc_merchant WHERE user_id=? ORDER BY merchant_id DESC LIMIT 1"+(lock?" FOR UPDATE":""),uid);
    }
    public BigDecimal requiredBond(){
        Map<String,Object> row=db.one("SELECT config_value FROM auc_app_config WHERE config_key='shop.bond_amount'");
        check(row!=null,"店铺保证金配置缺失");return decimal(row.get("config_value"),999999);
    }
    private BigDecimal held(long mid){
        return (BigDecimal)db.one("SELECT COALESCE(SUM(amount),0) amount FROM auc_shop_bond WHERE merchant_id=? AND refunded_at IS NULL",mid).get("amount");
    }
    public Map<String,Object> account(long mid){
        Map<String,Object> a=db.one("SELECT available,frozen,host_rate AS hostRate FROM auc_shop_funds WHERE merchant_id=?",mid);
        if(a==null){a=new LinkedHashMap<>();for(String k:List.of("available","frozen","hostRate"))a.put(k,BigDecimal.ZERO);}
        a.put("bondHeld",held(mid));a.put("bondRequired",requiredBond());
        a.put("closure",db.one("SELECT requested_at AS requestedAt,DATE_FORMAT(refund_at,'%Y-%m-%d') AS refundAt,closed_at AS closedAt FROM auc_shop_closure WHERE merchant_id=?",mid));
        return a;
    }
    public Map<String,Object> mine(long uid){
        Map<String,Object> m=merchant(uid,false);
        if(m==null || !List.of("approved","closing","closed").contains(m.get("status")))return null;
        return account(((Number)m.get("mid")).longValue());
    }
    public List<Map<String,Object>> withdrawals(long uid) {
        return db.list("SELECT w.withdrawal_id AS id,w.withdrawal_no AS title,w.amount AS price," +
            "CONCAT(CASE w.status WHEN 'pending' THEN '待审核' WHEN 'approved' THEN '待打款' WHEN 'paid' THEN '已打款' WHEN 'rejected' THEN '已驳回' ELSE w.status END,' · ',DATE_FORMAT(w.created_at,'%Y-%m-%d %H:%i')) AS meta " +
            "FROM auc_withdrawal w JOIN auc_shop_fund_withdrawal s ON s.withdrawal_id=w.withdrawal_id WHERE w.user_id=? ORDER BY w.withdrawal_id DESC LIMIT 100",uid);
    }
    public void rate(long mid,Object value){
        BigDecimal rate=decimal(value,100);
        db.update("INSERT INTO auc_shop_funds(merchant_id,host_rate) VALUES(?,?) ON DUPLICATE KEY UPDATE host_rate=VALUES(host_rate)",mid,rate);
    }
    public void changeBond(Object amount,String operator){
        db.update("UPDATE auc_app_config SET config_value=?,updated_by=? WHERE config_key='shop.bond_amount'",decimal(amount,999999).toPlainString(),operator);
    }
    private void wallet(long uid,BigDecimal amount,long bond,boolean refund){
        String condition=refund?"balance+?<=999999999999.99":"balance>=?";
        BigDecimal delta=refund?amount:amount.negate();
        check(db.update("UPDATE auc_user SET balance=balance+?,version=version+1 WHERE user_id=? AND "+condition,delta,uid,amount)==1,"个人账户余额不足或超出范围");
        db.update("INSERT INTO auc_wallet_tx(tx_no,user_id,tx_type,direction,amount,balance_after,related_type,related_id,remark) SELECT ?,user_id,?,?,?,balance,'shop_bond',?,? FROM auc_user WHERE user_id=?",
            (refund?"BOND_BACK_":"BOND_PAY_")+bond,refund?"shop_bond_refund":"shop_bond",refund?"income":"expense",amount,bond,refund?"退店保证金原路退回":"缴纳店铺保证金",uid);
    }
    @Transactional(rollbackFor = Exception.class)
    public void payBond(long uid,Object expected){
        Map<String,Object> m=merchant(uid,true);check(m!=null&&"approved".equals(m.get("status")),"店铺不可缴纳保证金");
        long mid=((Number)m.get("mid")).longValue();
        BigDecimal due=requiredBond().subtract(held(mid));
        if(due.signum()<=0)return;
        check(due.compareTo(decimal(expected,999999))==0,"应缴金额已变化，请刷新确认");
        long id=db.insert("INSERT INTO auc_shop_bond(merchant_id,payer_id,amount) VALUES(?,?,?)",mid,uid,due);
        wallet(uid,due,id,false);
    }
    @Transactional(rollbackFor = Exception.class)
    public void freeze(long uid,long wid,BigDecimal amount){
        Map<String,Object> m=merchant(uid,true);check(m!=null&&"approved".equals(m.get("status")),"店铺不可提现");
        long mid=((Number)m.get("mid")).longValue();
        boolean platformShop = db.count("SELECT COUNT(*) FROM auc_platform_shop WHERE merchant_id=?",mid) == 1;
        check(platformShop || held(mid).compareTo(requiredBond())>=0,"请先缴足店铺保证金，再提取店铺货款");
        check(db.update("UPDATE auc_shop_funds SET available=available-?,frozen=frozen+? WHERE merchant_id=? AND available>=?",amount,amount,mid,amount)==1,"店铺可提现余额不足");
        db.update("INSERT INTO auc_shop_fund_withdrawal(withdrawal_id,merchant_id,amount) VALUES(?,?,?)",wid,mid,amount);
    }
    @Transactional(rollbackFor = Exception.class)
    public boolean finish(long wid,boolean paid){
        Map<String,Object> w=db.one("SELECT * FROM auc_shop_fund_withdrawal WHERE withdrawal_id=? FOR UPDATE",wid);
        if(w==null)return false;
        check("frozen".equals(w.get("state")),"店铺提现已处理");
        Object amount=w.get("amount");
        check(db.update("UPDATE auc_shop_funds SET frozen=frozen-?,available=available+? WHERE merchant_id=? AND frozen>=?",amount,paid?BigDecimal.ZERO:amount,w.get("merchant_id"),amount)==1,"店铺冻结金额异常");
        db.update("UPDATE auc_shop_fund_withdrawal SET state=? WHERE withdrawal_id=?",paid?"paid":"released",wid);return true;
    }
    private boolean cleared(long mid){
        return db.count("SELECT COUNT(*) FROM auc_goods WHERE merchant_id=? AND status='on_sale'",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_auction a JOIN auc_goods g ON g.goods_id=a.goods_id WHERE g.merchant_id=? AND a.status IN ('preview','running','paused')",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_order WHERE merchant_id=? AND status NOT IN ('received','completed','cancelled','refunded')",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_order_settlement WHERE merchant_id=? AND status='pending'",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_paypal_payment WHERE merchant_id=? AND status IN ('review','refund_pending')",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_sqb_payment WHERE merchant_id=? AND status IN ('review','refund_pending')",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_wechat_payment WHERE merchant_id=? AND status IN ('review','refunding')",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_alipay_payment WHERE merchant_id=? AND status IN ('review','refunding')",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_shop_funds WHERE merchant_id=? AND (available<>0 OR frozen<>0)",mid)==0
            && db.count("SELECT COUNT(*) FROM auc_deposit d JOIN auc_auction a ON a.auction_id=d.auction_id JOIN auc_goods g ON g.goods_id=a.goods_id WHERE g.merchant_id=? AND d.status IN ('frozen','review')",mid)==0;
    }
    @Transactional(rollbackFor = Exception.class)
    public void close(long uid){
        Map<String,Object> m=merchant(uid,true);check(m!=null,"没有可关闭的店铺");long mid=((Number)m.get("mid")).longValue();
        if(List.of("closing","closed").contains(m.get("status")))return;
        check("approved".equals(m.get("status")) && db.count("SELECT COUNT(*) FROM auc_platform_shop WHERE merchant_id=?",mid)==0,"当前店铺不可退店");
        check(cleared(mid),"请先下架商品，处理完订单、售后与竞拍，结清店铺余额及提现");
        db.update("INSERT INTO auc_shop_closure(merchant_id,requested_at,refund_at) VALUES(?,NOW(),DATE_ADD(NOW(),INTERVAL 30 DAY))",mid);
        db.update("UPDATE auc_merchant SET status='closing' WHERE merchant_id=?",mid);
    }
    @Transactional(rollbackFor = Exception.class)
    public void refundDue(long mid){
        Map<String,Object> m=db.one("SELECT status FROM auc_merchant WHERE merchant_id=? FOR UPDATE",mid);
        if(m==null||!"closing".equals(m.get("status"))||db.count("SELECT COUNT(*) FROM auc_shop_closure WHERE merchant_id=? AND closed_at IS NULL AND refund_at<=NOW()",mid)==0||!cleared(mid))return;
        for(Map<String,Object> b:db.list("SELECT id,payer_id,amount FROM auc_shop_bond WHERE merchant_id=? AND refunded_at IS NULL ORDER BY id FOR UPDATE",mid)){
            long id=((Number)b.get("id")).longValue();wallet(((Number)b.get("payer_id")).longValue(),(BigDecimal)b.get("amount"),id,true);
            db.update("UPDATE auc_shop_bond SET refunded_at=NOW() WHERE id=?",id);
        }
        db.update("UPDATE auc_shop_closure SET closed_at=NOW() WHERE merchant_id=?",mid);
        db.update("UPDATE auc_merchant SET status='closed' WHERE merchant_id=?",mid);
    }
    @Scheduled(fixedDelay=3600000,initialDelay=60000)
    public void refundClosures(){
        for(Map<String,Object> row:db.list("SELECT merchant_id FROM auc_shop_closure WHERE closed_at IS NULL AND refund_at<=NOW() ORDER BY refund_at")){
            long mid=((Number)row.get("merchant_id")).longValue();
            try{tx.executeWithoutResult(status->refundDue(mid));}catch(RuntimeException ex){org.slf4j.LoggerFactory.getLogger(ShopFunds.class).warn("Shop closure refund pending for {}",mid,ex);}
        }
    }
}
