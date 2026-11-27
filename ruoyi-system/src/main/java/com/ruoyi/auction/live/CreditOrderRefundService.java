package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.DepositSettlement;
import com.ruoyi.auction.service.PayPalOrderGuard;
import com.ruoyi.auction.service.ProductSkus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Unshipped goods refunds return consumption credit to its original batches, never cash income. */
@Service
public class CreditOrderRefundService {
    @Autowired LiveStore db;
    @Autowired AuctionMapper orders;
    @Autowired LiveGiftWallet wallet;
    @Autowired PayPalOrderGuard paymentGuard;
    private static BigDecimal amount(Object value){return new BigDecimal(String.valueOf(value)).setScale(2);}
    private static int version(Map<String,Object> row){return Integer.parseInt(String.valueOf(row.get("version")));}

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> refund(long oid,String reason,String operator,Object expectedAmount){
        reason=text(reason,255,true);require(reason.length()>=4,"请填写4至255字的退款原因");
        operator=text(operator,64,true);
        Map<String,Object> found=orders.selectOrder(oid,null);require(found!=null,"订单不存在");
        long uid=id(found.get("userId"));Map<String,Object> order=orders.lockOrder(oid,uid);
        require(order!=null&&Arrays.asList("normal","auction").contains(order.get("orderType")),"仅支持普通商品或竞拍成交订单退回充值余额");
        List<Map<String,Object>> payments=db.list("SELECT * FROM auc_payment WHERE order_id=? AND status IN ('success','refunded') FOR UPDATE",oid);
        require(payments.size()==1,"订单收款记录异常，请先核对");Map<String,Object> p=payments.get(0);
        BigDecimal paid=amount(order.get("payAmount"));
        BigDecimal confirmed;
        try{confirmed=new BigDecimal(String.valueOf(expectedAmount)).setScale(2,java.math.RoundingMode.UNNECESSARY);}
        catch(RuntimeException invalid){throw new com.ruoyi.common.exception.ServiceException("请重新打开订单确认退款金额");}
        require(confirmed.signum()>0&&confirmed.compareTo(paid)==0,"订单金额已变化，请重新打开订单确认退款");
        require(LiveGiftWallet.CHANNEL.equals(p.get("channel"))&&id(p.get("user_id"))==uid&&amount(p.get("amount")).compareTo(paid)==0,"仅支持原充值余额支付订单全额退回");
        Map<String,Object> settlement=orders.lockOrderSettlement(oid);
        if("refunded".equals(order.get("status"))){
            require("refunded".equals(p.get("status"))&&settlement!=null&&"cancelled".equals(settlement.get("status"))
                &&db.one("SELECT id FROM auc_credit_tx WHERE tx_no=? AND user_id=? AND amount=? FOR UPDATE","CREDIT_RETURN_"+oid,uid,paid)!=null,"退款记录不一致，请人工核查");
            return map("orderId",oid,"status","refunded","amount",paid);
        }
        require(Arrays.asList("pending_shipment","paid").contains(order.get("status"))&&"success".equals(p.get("status")),"仅支持已付款、尚未发货的订单退款");
        require(settlement!=null&&"pending".equals(settlement.get("status")),"订单已结算或结算记录异常，不能退款");
        require(db.one("SELECT order_id FROM auc_order WHERE order_id=? AND shipped_at IS NULL AND received_at IS NULL AND completed_at IS NULL FOR UPDATE",oid)!=null
            &&db.list("SELECT shipment_id FROM auc_shipment WHERE order_id=? FOR UPDATE",oid).isEmpty(),"订单已有发货记录，不能退款");
        paymentGuard.requireNoPendingPayment(oid);
        wallet.restore(oid,uid,paid,reason);
        restoreDeposit(order,String.valueOf(p.get("payment_no")));
        for(Map<String,Object> item:orders.selectOrderItems(oid))ProductSkus.restore(orders,item);
        require(orders.cancelOrderSettlement(oid)==1,"退款结算取消失败");
        require(orders.updateOrderStatus(oid,String.valueOf(order.get("status")),"refunded",null,version(order))==1
            &&db.update("UPDATE auc_payment SET status='refunded',updated_at=NOW() WHERE payment_no=? AND status='success'",p.get("payment_no"))==1,"退款状态已变化，请重试");
        db.insert("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) VALUES(0,?,'credit_order_refund',?,?,'')",operator,oid,
            JSON.toJSONString(map("orderId",oid,"userId",uid,"amount",paid,"paymentNo",p.get("payment_no"),"reason",reason)));
        return map("orderId",oid,"status","refunded","amount",paid);
    }

    /** Same deposit provenance rules as external-payment order refunds. Credit itself never enters auc_user.balance. */
    private void restoreDeposit(Map<String,Object> order,String paymentNo){
        if(!"auction".equals(order.get("orderType")))return;
        long uid=id(order.get("userId"));Map<String,Object>d=orders.selectDeposit(id(order.get("auctionId")),uid);
        require(d!=null,"退款保证金记录缺失，请人工核查");String status=String.valueOf(d.get("status"));
        if("released".equals(status))return;
        Long source=DepositSettlement.paidOrder(d.get("acceptedRules"));
        if(source!=null){
            if("frozen".equals(status))require(orders.updateDepositStatus(id(d.get("depositId")),"frozen","released")==1&&DepositSettlement.refundPaid(orders,d,"中拍订单已退款，保证金原路退回"),"退款保证金释放失败");
            else if(Arrays.asList("applied","deducted").contains(status)){
                require(orders.updateDepositStatus(id(d.get("depositId")),status,"refunded")==1,"保证金退回失败");
                orders.flagDepositOrder(source,"中拍订单已退款，已抵扣的保证金需财务原路退回");
            }else require(false,"保证金需人工核查后处理退款账本");
            return;
        }
        BigDecimal value;
        if("frozen".equals(status)){
            value=amount(d.get("amount"));require(orders.updateDepositStatus(id(d.get("depositId")),"frozen","released")==1&&orders.releaseFrozenBalance(uid,value)==1,"退款保证金释放失败");
        }else if(Arrays.asList("applied","deducted").contains(status)){
            value=amount(order.get("discountAmount"));require(value.signum()>=0&&value.compareTo(amount(d.get("amount")))<=0&&amount(d.get("forfeitedAmount")).signum()==0,"退款保证金抵扣记录异常");
            Map<String,Object>user=orders.lockUserBalanceById(uid);BigDecimal before=amount(user.get("balance")),after=before.add(value);
            require(after.compareTo(new BigDecimal("999999999999.99"))<=0&&orders.updateDepositStatus(id(d.get("depositId")),status,"refunded")==1&&orders.adjustUserBalance(uid,before,after,version(user))==1,"保证金退回失败");
        }else{require(false,"保证金需人工核查后处理退款账本");return;}
        Map<String,Object>tx=map("txNo","CDR"+paymentNo,"userId",uid,"txType","deposit_release","direction","frozen".equals(status)?"unfreeze":"income",
            "amount",value,"balanceAfter",orders.selectUserById(uid).get("balance"),"relatedType","order","relatedId",order.get("orderId"),"remark","尾款退回充值余额，原账户保证金单独退回");
        require(orders.insertWalletTx(tx)==1,"保证金退款流水写入失败");
    }
}
