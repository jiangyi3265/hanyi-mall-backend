package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.mapper.ShouqianbaMapper;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Locks order before payment. All provider calls occur outside accounting locks. */
@Service
public class ShouqianbaPaymentService {
    @Autowired(required=false) private WechatOrderGuard wechat;
    @Autowired private AuctionMapper orders;
    @Autowired private ShouqianbaMapper payments;
    @Autowired private ShouqianbaOrderGuard guard;
    @Autowired private PayPalOrderGuard paypal;
    @Autowired(required=false) private AlipayOrderGuard alipay;
    @Autowired private ShouqianbaConfiguration config;
    @Autowired private ShouqianbaGateway gateway;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired(required=false) private com.ruoyi.auction.live.LiveCommerce liveCommerce;
    @Autowired(required=false) private com.ruoyi.auction.live.LiveDeposits liveDeposits;
    @Autowired(required=false) private com.ruoyi.auction.live.LiveGiftWallet creditWallet;
    private <T>T tx(java.util.function.Supplier<T> work){return new TransactionTemplate(transactionManager).execute(s->work.get());}
    public boolean available(){return guard.storageReady();}
    public boolean ready(){return config.ready()&&available();}
    private String eligibility(Map<String,Object> o){
        if(!"pending_payment".equals(o.get("status")))return "订单无需付款";
        if(!Arrays.asList("normal","auction","live_appraisal","live_gift","live_deposit","live_gift_recharge").contains(o.get("orderType")))return "该订单暂不支持收钱吧";
        if(!Objects.equals(id(o.get("merchantId")),PlatformShop.merchantId(orders))){
            Map<String,Object> m=orders.selectMerchantById(id(o.get("merchantId")));
            if(m==null||!"approved".equals(m.get("status")))return "该商家暂不可收款";
        }
        try{ShouqianbaProtocol.cents(money(o.get("payAmount")));}catch(RuntimeException e){return "订单金额不支持此付款方式";}
        return "";
    }
    private Date deadline(Map<String,Object> o){
        if(o.get("paymentDeadline") instanceof Date)return (Date)o.get("paymentDeadline");
        if(!(o.get("createdAt") instanceof Date))throw error("订单付款期限不完整");
        return new Date(((Date)o.get("createdAt")).getTime()+30*60_000L);
    }
    public Map<String,Object> configuration(Long userId,Long orderId){
        Map<String,Object> out=new LinkedHashMap<>();boolean ready=ready();out.put("ready",ready);out.put("enabled",config.enabled());out.put("environment","live");
        out.put("message",ready?"":"收钱吧暂不可用，请稍后重试");
        if(orderId!=null){Map<String,Object> o=orders.selectOrder(orderId,userId);if(o==null)throw error("订单不存在或无权查看");
            String reason=eligibility(o);out.put("eligible",ready&&reason.isEmpty());out.put("reason",reason.isEmpty()?out.get("message"):reason);
            Map<String,Object> p=guard.active(orderId);if(p!=null)out.put("activePayment",view(p));}
        return out;
    }
    public Map<String,Object> create(Long userId,Long orderId){
        if(!ready())throw error("收钱吧暂不可用，请稍后重试");
        Map<String,Object> p=tx(()->{
            Map<String,Object> o=orders.lockOrder(orderId,userId);if(o==null)throw error("订单不存在或无权查看");
            String reason=eligibility(o);if(!reason.isEmpty())throw error(reason);
            if(wechat!=null)wechat.requireNoPendingPayment(orderId);
            if(paypal.active(orderId)!=null)throw error("该订单已有PayPal付款，请先核对");
            if(alipay!=null)alipay.requireNoPendingPayment(orderId);
            Map<String,Object> existing=guard.active(orderId);
            if(existing!=null){sameTerminal(existing);if(!"pending".equals(existing.get("status")))throw error("款项正在核查，请勿重新付款");
                if(money(existing.get("amount")).compareTo(money(o.get("payAmount")))!=0)throw error("订单金额变化，请先核查原付款");return existing;}
            if(!deadline(o).after(new Date(System.currentTimeMillis()+60_000)))throw error("订单剩余付款时间不足");
            Map<String,Object> row=new HashMap<>();row.put("paymentNo","SQ"+UUID.randomUUID().toString().replace("-","").substring(0,30));
            for(String k:Arrays.asList("orderId","orderNo","userId","merchantId"))row.put(k,o.get(k));
            row.put("environment","live");row.put("expectedTerminalSn",config.terminalSn());row.put("amount",money(o.get("payAmount")));
            row.put("status","pending");row.put("activeOrderId",orderId);row.put("payableUntil",deadline(o));payments.insert(row);return payments.find(text(row.get("paymentNo")));
        });
        Map<String,Object> out=view(p);out.put("checkoutUrl",gateway.checkoutUrl(p));return out;
    }
    private Map<String,Object> payment(String no){if(!available()||no==null||!no.matches("SQ[a-f0-9]{30}"))throw error("支付单不存在");Map<String,Object> p=payments.find(no);if(p==null)throw error("支付单不存在");return p;}
    private <T>T locked(String no,Function<Map<String,Object>,T> work){Map<String,Object> p=payment(no);return tx(()->{if(orders.lockOrder(id(p.get("orderId")),id(p.get("userId")))==null)throw error("关联订单不存在");return work.apply(payments.lock(no));});}
    private void sameTerminal(Map<String,Object> p){if(!config.credentialsReady()||!Objects.equals(p.get("expectedTerminalSn"),config.terminalSn()))throw error("收款终端配置变化，请联系平台核查");}
    private void save(Map<String,Object> p){if(payments.update(p)!=1)throw error("支付状态更新失败");}
    private void checked(Map<String,Object> p){p.put("lastCheckedAt",new Date());p.put("leaseUntil",null);save(p);}
    public Map<String,Object> status(Long uid,Long oid,String no){Map<String,Object> p=payment(no);if(!Objects.equals(uid,id(p.get("userId")))||!Objects.equals(oid,id(p.get("orderId"))))throw error("支付单不存在或无权查看");return reconcile(no);}
    public Map<String,Object> reconcile(String no){
        Map<String,Object> initial=payment(no);sameTerminal(initial);
        boolean claimed=locked(no,p->{
            if(p.get("leaseUntil") instanceof Date&&((Date)p.get("leaseUntil")).after(new Date()))return false;
            if(p.get("lastCheckedAt") instanceof Date&&((Date)p.get("lastCheckedAt")).getTime()>System.currentTimeMillis()-5000)return false;
            p.put("leaseUntil",new Date(System.currentTimeMillis()+45000));save(p);return true;});
        if(claimed){try{apply(no,gateway.query(no,text(initial.get("expectedTerminalSn"))));}
            catch(VerificationFailure e){locked(no,p->{review(p,"收钱吧付款资料不匹配，请人工核查");return null;});}
            catch(RuntimeException e){locked(no,p->{if(!"review".equals(p.get("status")))p.put("lastError","付款结果暂未确认，请稍后查询，勿重复付款");checked(p);return null;});}}
        return view(payment(no));
    }
    public void notification(byte[] raw,String authorization){
        JSONObject n=gateway.verifyNotification(raw,authorization);String no=n.getString("client_sn");Map<String,Object> p=payment(no);sameTerminal(p);
        verify(ShouqianbaProtocol.cents(money(p.get("amount"))).equals(n.getString("total_amount")),"通知金额不匹配");
        // Re-query with this terminal's credentials, both to bind the merchant and
        // to avoid applying replayed/out-of-order signed notification snapshots.
        ShouqianbaGateway.Trade trade=gateway.query(no,text(p.get("expectedTerminalSn")));
        verify(!"NOT_FOUND".equals(trade.status),"通知订单尚未查到");
        verify(Objects.equals(n.getString("sn"),trade.providerNo),"通知交易关联不匹配");
        apply(no,trade); // Return success only after this transaction commits.
    }
    private void apply(String no,ShouqianbaGateway.Trade t){locked(no,p->{
        sameTerminal(p);
        if("NOT_FOUND".equals(t.status)){
            // A signed WAP link has no documented expiry. Never release the order
            // or mark failed merely because a query cannot yet find the trade.
            if(!"review".equals(p.get("status")))p.put("lastError","尚未确认付款，请继续付款或稍后查询");checked(p);return null;}
        verify(no.equals(t.paymentNo),"支付单关联不匹配");
        verify(t.providerNo!=null&&t.providerNo.matches("[0-9]{16}"),"收钱吧交易号无效");
        verify(ShouqianbaProtocol.cents(money(p.get("amount"))).equals(t.amount),"付款金额不匹配");
        verify(p.get("providerTradeNo")==null||t.providerNo.equals(p.get("providerTradeNo")),"收款交易关联变化");
        p.put("providerTradeNo",t.providerNo);p.put("payway",t.payway);
        // Before payment the channel trade number may not exist yet. Treat only
        // an exact empty value in documented unpaid states as absent; keep PAID
        // validation strict and never erase an already-bound channel number.
        boolean channelNotCreated="".equals(t.tradeNo)&&Arrays.asList("CREATED","PAY_ERROR").contains(t.status);
        if(t.tradeNo!=null&&!channelNotCreated){verify(t.tradeNo.matches("[0-9A-Za-z_-]{1,64}"),"支付通道交易号无效");
            verify(p.get("channelTradeNo")==null||t.tradeNo.equals(p.get("channelTradeNo")),"支付通道关联变化");p.put("channelTradeNo",t.tradeNo);}
        if(Arrays.asList("REFUNDED","PARTIAL_REFUNDED","REFUND_INPROGRESS","REFUND_ERROR","CANCEL_INPROGRESS","CANCEL_ERROR").contains(t.status)){
            if((liveCommerce!=null&&liveCommerce.ownsRefund(no))||(liveDeposits!=null&&liveDeposits.ownsRefund(no))||(creditWallet!=null&&creditWallet.ownsRefund(no,t.amount,t.netAmount))){checked(p);return null;}
            review(p,"收钱吧出现退款或撤单，请核对商城售后及结算记录");return null;}
        if("PAID".equals(t.status)){
            if(!Objects.equals(t.amount,t.netAmount)){review(p,"实收金额与订单不一致，请核查退款或优惠明细");return null;}
            if("completed".equals(p.get("status"))){p.put("lastError",null);checked(p);return null;}
            if(!"pending".equals(p.get("status"))){review(p,"已关闭或待核查付款出现收款，请人工核对");return null;}
            Map<String,Object> o=orders.selectOrder(id(p.get("orderId")),id(p.get("userId")));
            if(!"pending_payment".equals(o.get("status"))||money(o.get("payAmount")).compareTo(money(p.get("amount")))!=0
                ||!Objects.equals(id(o.get("merchantId")),id(p.get("merchantId")))){review(p,"订单已变化但收钱吧已收款，请人工核对");return null;}
            if((wechat!=null&&wechat.active(id(p.get("orderId")))!=null)||paypal.active(id(p.get("orderId")))!=null||(alipay!=null&&alipay.blocksPayment(id(p.get("orderId"))))){review(p,"订单出现其他渠道付款，请人工核对");return null;}
            Map<String,Object> ledger=new HashMap<>();for(String k:Arrays.asList("paymentNo","orderId","userId","amount"))ledger.put(k,p.get(k));ledger.put("channel","shouqianba");ledger.put("status","pending");
            if(orders.selectPaymentByNo(no)!=null)throw error("支付账本已有记录，请人工核对");
            orders.insertPayment(ledger);
            if(orders.markPaymentSuccess(no,t.providerNo,"shouqianba verified query")!=1||orders.updateOrderStatus(id(p.get("orderId")),"pending_payment","pending_shipment","paid_at",((Number)o.get("version")).intValue())!=1)throw error("付款入账状态冲突");
            DepositSettlement.onOrder(orders,o,"paid");
            if(com.ruoyi.auction.live.LiveGiftWallet.ORDER_TYPE.equals(o.get("orderType"))){if(creditWallet==null)throw error("充值账本服务未配置");creditWallet.creditConfirmed(o,no);}
            p.put("status","completed");p.put("paidAt",new Date());p.put("lastError",null);checked(p);return null;}
        if(Arrays.asList("PAY_CANCELED","CANCELED").contains(t.status)){
            if(Arrays.asList("completed","review").contains(p.get("status")))review(p,"已收款交易发生撤单，请核对售后及结算");
            else{p.put("status","closed");p.put("activeOrderId",null);p.put("lastError",null);checked(p);}return null;}
        // Uncertain states are never terminal failures, nor can they undo payment.
        if(!Arrays.asList("CREATED","PAY_ERROR").contains(t.status)){review(p,"未知支付状态，请人工核查");return null;}
        if("pending".equals(p.get("status")))p.put("lastError","付款结果待确认，请稍后查询，勿重复付款");checked(p);return null;
    });}
    private void review(Map<String,Object> p,String reason){
        // Repeated queries must not replace the original evidence with a later
        // generic "already under review" message. Manual review remains required.
        if(!"review".equals(p.get("status"))||text(p.get("lastError")).trim().isEmpty())p.put("lastError",reason);
        p.put("status","review");checked(p);}
    public List<Map<String,Object>> list(Map<String,Object> q){List<Map<String,Object>> rows=payments.list(q);for(Map<String,Object> p:rows)p.remove("expectedTerminalSn");return rows;}
    public Map<String,Object> detail(String no){return view(payment(no));}
    private Map<String,Object> view(Map<String,Object> p){Map<String,Object> r=new LinkedHashMap<>();for(String k:Arrays.asList("paymentNo","orderId","orderNo","amount","status","providerTradeNo","channelTradeNo","payway","paidAt","createdAt","updatedAt","lastCheckedAt"))r.put(k,p.get(k));r.put("environment","live");r.put("currency","CNY");r.put("paid","completed".equals(p.get("status")));r.put("message",p.get("lastError"));return r;}
    @Scheduled(fixedDelay=60000L,initialDelay=60000L)public void reconcileDue(){if(!config.credentialsReady()||!available())return;for(Map<String,Object> p:payments.due("live")){try{reconcile(text(p.get("paymentNo")));}catch(RuntimeException ignored){}}}
    static BigDecimal money(Object v){try{return new BigDecimal(v.toString()).setScale(2,java.math.RoundingMode.UNNECESSARY);}catch(RuntimeException e){throw error("金额格式错误");}}
    private static String text(Object v){return v==null?"":v.toString();}
    private static Long id(Object v){return v==null?null:Long.valueOf(v.toString());}
    private static final class VerificationFailure extends RuntimeException {VerificationFailure(String message){super(message);}}
    private static void verify(boolean ok,String message){if(!ok)throw new VerificationFailure(message);}
    private static ServiceException error(String m){return new ServiceException(m);}
}
