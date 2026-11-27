package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.auction.mapper.AlipayMapper;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** All accounting locks business order first and payment second. No network calls under these locks. */
@Service
public class AlipayPaymentService {
    @Autowired(required=false) private WechatOrderGuard wechat;
    @Autowired private AuctionMapper orders;
    @Autowired private AlipayMapper payments;
    @Autowired private AlipayOrderGuard guard;
    @Autowired private PayPalOrderGuard paypal;
    @Autowired private AlipayConfiguration config;
    @Autowired private AlipayGateway gateway;
    @Autowired private PlatformTransactionManager transactionManager;
    private <T> T tx(java.util.function.Supplier<T> action) { return new TransactionTemplate(transactionManager).execute(s->action.get()); }
    public boolean available() { return guard.storageReady(); }
    public boolean ready() { return config.ready() && available(); }
    private String eligibility(Map<String,Object> order) {
        if (!Objects.equals(id(order.get("merchantId")),PlatformShop.merchantId(orders))) return "支付宝目前支持官方自营商品";
        if (!"normal".equals(order.get("orderType"))) return "该订单暂不支持支付宝";
        if (!"pending_payment".equals(order.get("status"))) return "订单无需付款";
        BigDecimal amount=money(order.get("payAmount"));
        if (amount.signum()<=0 || amount.compareTo(new BigDecimal("99999999.99"))>0) return "订单金额超出支付宝支持范围";
        if (!deadline(order).after(new Date(System.currentTimeMillis()+60_000))) return "订单剩余付款时间不足，请选择其他付款方式";
        return "";
    }
    private Date deadline(Map<String,Object> order) {
        if (order.get("paymentDeadline") instanceof Date) return (Date)order.get("paymentDeadline");
        if (!(order.get("createdAt") instanceof Date)) throw error("订单付款期限资料不完整");
        return new Date(((Date)order.get("createdAt")).getTime()+30*60_000);
    }
    public Map<String,Object> configuration(Long userId,Long orderId) {
        Map<String,Object> out=new LinkedHashMap<>(); boolean ready=ready(); out.put("ready",ready); out.put("enabled",config.enabled());
        out.put("environment",config.environment()); out.put("message",ready?"":"支付宝暂不可用，请选择其他付款方式");
        if (orderId!=null) {
            Map<String,Object> order=orders.selectOrder(orderId,userId); if (order==null) throw error("订单不存在或无权查看");
            String reason=eligibility(order); out.put("eligible",ready && reason.isEmpty());
            out.put("reason",!reason.isEmpty()?reason:out.get("message"));
            Map<String,Object> p=guard.active(orderId); if (p!=null) out.put("activePayment",view(p));
        }
        return out;
    }
    public Map<String,Object> create(Long userId,Long orderId) {
        if (!ready()) throw error("支付宝暂不可用，请选择其他付款方式");
        Map<String,Object> p=tx(()->{
            Map<String,Object> order=orders.lockOrder(orderId,userId); if (order==null) throw error("订单不存在或无权查看");
            String reason=eligibility(order); if (!reason.isEmpty()) throw error(reason);
            paypal.requireNoPayPalPayment(orderId);
            Map<String,Object> existing=guard.active(orderId);
            if (existing!=null) {
                sameAccount(existing);
                if (!"pending".equals(existing.get("status"))) throw error("该订单款项正在核查，请勿重新付款");
                if (money(existing.get("amount")).compareTo(money(order.get("payAmount")))!=0) throw error("订单金额已变化，请先核查原付款");
                return existing;
            }
            Map<String,Object> row=new LinkedHashMap<>(); row.put("paymentNo","AL"+UUID.randomUUID().toString().replace("-",""));
            for (String key:Arrays.asList("orderId","orderNo","userId","merchantId")) row.put(key,order.get(key));
            row.put("environment",config.environment()); row.put("expectedAppId",config.appId()); row.put("expectedSellerId",config.sellerId());
            row.put("amount",money(order.get("payAmount"))); row.put("status","pending"); row.put("activeOrderId",orderId);
            row.put("payableUntil",deadline(order)); payments.insert(row); return payments.find(text(row.get("paymentNo")));
        });
        Map<String,Object> out=view(p); out.put("checkoutUrl",gateway.checkoutUrl(p)); return out;
    }
    private Map<String,Object> payment(String no) {
        if (!available() || no==null || !no.matches("AL[a-f0-9]{32}")) throw error("支付单不存在");
        Map<String,Object> p=payments.find(no); if(p==null) throw error("支付单不存在"); return p;
    }
    private void owned(Long userId,Long orderId,String no) {
        Map<String,Object> p=payment(no);
        if (!Objects.equals(userId,id(p.get("userId"))) || !Objects.equals(orderId,id(p.get("orderId")))) throw error("支付单不存在或无权查看");
    }
    private <T> T locked(String no,Function<Map<String,Object>,T> work) {
        Map<String,Object> p=payment(no);
        return tx(()->{ if(orders.lockOrder(id(p.get("orderId")),id(p.get("userId")))==null) throw error("关联订单不存在"); return work.apply(payments.lock(no)); });
    }
    private void save(Map<String,Object> p) { if(payments.update(p)!=1) throw error("支付状态更新失败"); }
    private void sameAccount(Map<String,Object> p) {
        if (!config.credentialsReady() || !Objects.equals(p.get("environment"),config.environment())
            || !Objects.equals(p.get("expectedAppId"),config.appId()) || !Objects.equals(p.get("expectedSellerId"),config.sellerId()))
            throw error("支付宝收款账户配置已变化，请联系平台核查");
    }
    public Map<String,Object> status(Long userId,Long orderId,String no) { owned(userId,orderId,no); return reconcile(no); }
    public Map<String,Object> close(Long userId,Long orderId,String no) {
        owned(userId,orderId,no); Map<String,Object> p=payment(no); sameAccount(p);
        if (!"pending".equals(p.get("status"))) return view(p);
        boolean closed=gateway.close(no);
        return reconcile(no,closed);
    }
    public Map<String,Object> reconcile(String no) { return reconcile(no,false); }
    private Map<String,Object> reconcile(String no,boolean force) {
        Map<String,Object> original=payment(no); sameAccount(original);
        if (!Arrays.asList("pending","completed").contains(original.get("status"))) return view(original);
        boolean claimed=locked(no,p->{
            if (!Arrays.asList("pending","completed").contains(p.get("status"))) return false;
            if (p.get("leaseUntil") instanceof Date && ((Date)p.get("leaseUntil")).after(new Date())) return false;
            if (!force && p.get("lastCheckedAt") instanceof Date && ((Date)p.get("lastCheckedAt")).getTime()>System.currentTimeMillis()-5000) return false;
            p.put("leaseUntil",new Date(System.currentTimeMillis()+30000));save(p);return true;
        });
        if (claimed) {
            try {
                AlipayGateway.Trade trade=gateway.query(no);
                if ("NOT_FOUND".equals(trade.status)) locked(no,p->{
                    // The signed WAP URL may still be opened. Do not release another channel until it has expired.
                    if ("pending".equals(p.get("status")) && ((Date)p.get("payableUntil")).getTime()+120000<System.currentTimeMillis()) {
                        p.put("status","closed");p.put("activeOrderId",null);p.put("lastError",null);
                    } else if ("pending".equals(p.get("status"))) p.put("lastError","尚未收到付款。原入口到期前仍可能使用，请继续付款或稍后核对");
                    checked(p); return null;
                });
                else apply(no,trade,false);
            } catch (RuntimeException e) {
                locked(no,p->{p.put("lastError","付款结果暂未确认，请稍后查询，勿重复付款");checked(p);return null;});
            }
        }
        return view(payment(no));
    }
    private void checked(Map<String,Object> p) { p.put("lastCheckedAt",new Date());p.put("leaseUntil",null);save(p); }
    public void notification(Map<String,String> fields) {
        if (!gateway.verifyNotification(fields)) throw new ServiceException("支付宝通知验签失败",401);
        String no=fields.get("out_trade_no"); Map<String,Object> p=payment(no); sameAccount(p);
        verify(Objects.equals(p.get("expectedAppId"),fields.get("app_id")),"应用不匹配");
        verify(Objects.equals(p.get("expectedSellerId"),fields.get("seller_id")),"收款商户不匹配");
        boolean refunded=fields.containsKey("refund_fee") && money(fields.get("refund_fee")).signum()>0;
        refunded=refunded || (fields.containsKey("refund_amount") && money(fields.get("refund_amount")).signum()>0);
        apply(no,new AlipayGateway.Trade(no,fields.get("trade_no"),fields.get("trade_status"),fields.get("total_amount")),refunded);
    }
    private void apply(String no,AlipayGateway.Trade trade,boolean refunded) {
        locked(no,p->{
            sameAccount(p); verify(no.equals(trade.paymentNo),"支付单关联不匹配");
            verify(trade.tradeNo!=null && trade.tradeNo.matches("[0-9]{16,100}"),"交易号无效");
            verify(money(p.get("amount")).compareTo(money(trade.amount))==0,"支付金额不匹配");
            verify(p.get("providerTradeNo")==null || trade.tradeNo.equals(p.get("providerTradeNo")),"收款交易号不匹配");
            p.put("providerTradeNo",trade.tradeNo);
            if (refunded) { review(p,"收到退款通知，请核对支付宝退款和商城售后记录");return null; }
            if ("TRADE_SUCCESS".equals(trade.status) || "TRADE_FINISHED".equals(trade.status)) {
                if ("completed".equals(p.get("status"))) { checked(p);return null; }
                if (!"pending".equals(p.get("status"))) { review(p,"已关闭或待核查付款出现到账，请人工核对");return null; }
                Map<String,Object> order=orders.selectOrder(id(p.get("orderId")),id(p.get("userId")));
                if (!"pending_payment".equals(order.get("status")) || money(order.get("payAmount")).compareTo(money(p.get("amount")))!=0
                    || !Objects.equals(id(order.get("merchantId")),id(p.get("merchantId")))) { review(p,"订单已变化但支付宝已到账，请人工核查");return null; }
                if ((wechat!=null&&wechat.active(id(p.get("orderId")))!=null)||paypal.active(id(p.get("orderId")))!=null) { review(p,"同一订单出现其他渠道付款，请人工核对");return null; }
                Map<String,Object> ledger=new HashMap<>();
                for(String key:Arrays.asList("paymentNo","orderId","userId","amount")) ledger.put(key,p.get(key));
                ledger.put("channel","alipay");ledger.put("status","pending");
                if(orders.selectPaymentByNo(no)!=null) throw error("支付账本已有记录，请人工核查");
                orders.insertPayment(ledger);
                if(orders.markPaymentSuccess(no,trade.tradeNo,"alipay verified payment")!=1
                    || orders.updateOrderStatus(id(p.get("orderId")),"pending_payment","pending_shipment","paid_at",((Number)order.get("version")).intValue())!=1)
                    throw error("支付入账状态冲突");
                DepositSettlement.onOrder(orders,order,"paid");
                p.put("status","completed");p.put("paidAt",new Date());p.put("lastError",null);checked(p);return null;
            }
            if ("TRADE_CLOSED".equals(trade.status)) {
                if ("completed".equals(p.get("status")) || "review".equals(p.get("status"))) review(p,"支付宝交易已关闭或退款，请人工核查到账及售后");
                else { p.put("status","closed");p.put("activeOrderId",null);p.put("lastError",null);checked(p); }
                return null;
            }
            verify("WAIT_BUYER_PAY".equals(trade.status),"未知交易状态");
            // Older WAIT notifications cannot undo a newer paid/closed/review state.
            if ("pending".equals(p.get("status"))) p.put("lastError",null);
            checked(p);return null;
        });
    }
    private void review(Map<String,Object> p,String message) { p.put("status","review");p.put("lastError",message);checked(p); }
    public List<Map<String,Object>> list(Map<String,Object> query) { return payments.list(query); }
    public Map<String,Object> detail(String no) { return view(payment(no)); }
    private Map<String,Object> view(Map<String,Object> p) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(String key:Arrays.asList("paymentNo","orderId","orderNo","amount","status","providerTradeNo","payableUntil","paidAt","createdAt","updatedAt","environment","lastCheckedAt")) result.put(key,p.get(key));
        result.put("currency","CNY");result.put("paid","completed".equals(p.get("status")));result.put("message",p.get("lastError"));return result;
    }
    @Scheduled(fixedDelay=60000L,initialDelay=45000L)
    public void reconcileDue() {
        if(!config.credentialsReady() || !available()) return;
        for(Map<String,Object> p:payments.due(config.environment())) { try { reconcile(text(p.get("paymentNo"))); } catch(RuntimeException ignored) { /* Retry durable pending rows next cycle. */ } }
    }
    static BigDecimal money(Object value) {
        if(value==null) throw error("金额资料不完整");
        try { return new BigDecimal(value.toString()).setScale(2,java.math.RoundingMode.UNNECESSARY); }
        catch(RuntimeException e) { throw error("金额格式不正确"); }
    }
    private static Long id(Object value) { return value==null?null:Long.valueOf(value.toString()); }
    private static String text(Object value) { return value==null?"":value.toString(); }
    private static void verify(boolean ok,String message) { if(!ok) throw error(message); }
    private static ServiceException error(String message) { return new ServiceException(message); }
}
