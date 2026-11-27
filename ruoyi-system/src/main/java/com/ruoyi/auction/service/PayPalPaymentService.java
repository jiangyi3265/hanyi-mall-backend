package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.mapper.PayPalMapper;
import com.ruoyi.common.exception.ServiceException;

/** Official-store checkout. Network operations deliberately run outside database transactions. */
@Service
public class PayPalPaymentService {
    @Autowired private AuctionMapper orders;
    @Autowired private PayPalMapper payments;
    @Autowired private PayPalOrderGuard guard;
    @Autowired private PayPalConfiguration config;
    @Autowired private PayPalRestClient client;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private com.ruoyi.auction.live.LiveGiftWallet creditWallet;
    @Autowired private com.ruoyi.auction.live.PayPalCreditRefunds creditRefunds;
    private static final Set<String> TERMINAL = new HashSet<>(Arrays.asList("closed", "failed", "refunded"));
    private static final long REQUEST_WINDOW_MS = 5 * 60 * 60 * 1000L;

    private <T> T transaction(java.util.function.Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }
    private void storage() { if (!guard.storageReady()) throw error("海外支付暂未开通"); }
    public boolean available() { return guard.storageReady(); }
    private void checkoutReady() { storage(); if (!config.ready()) throw error("海外支付暂不可用，请选择其他付款方式"); }
    private void sameEnvironment(Map<String,Object> p) {
        if (!config.credentialsReady() || !Objects.equals(p.get("environment"), config.environment())
                || !Objects.equals(p.get("expectedMerchantId"), config.merchantId()))
            throw error("支付账户配置已变化，请联系平台核查");
    }
    public Map<String,Object> configuration(Long userId, Long orderId) {
        Map<String,Object> result = new LinkedHashMap<>(config.publicConfig());
        boolean ready = config.ready() && guard.storageReady();
        result.put("ready", ready); result.put("merchantName", "翰艺拍卖");
        if (!ready) { result.remove("clientId"); result.put("cardEnabled",false); result.put("applePayEnabled",false); result.put("googlePayEnabled",false); result.put("message","海外支付暂不可用，请选择其他付款方式"); }
        if (orderId != null) {
            Map<String,Object> order = orders.selectOrder(orderId, userId);
            if (order == null) throw error("订单不存在或无权查看");
            String reason = eligibility(order);
            result.put("eligible", ready && reason.isEmpty());
            result.put("ineligibleReason", !reason.isEmpty() ? reason : ready ? "" : "海外支付暂不可用");
            Map<String,Object> active = guard.active(orderId);
            if (active != null) {
                result.put("activePayment", view(active, false));
                // A fixed provider order may be resumed until its original payment deadline.
                // This scope never makes quote()/create() eligible when the exchange rate is stale.
                if (!ready && reason.isEmpty() && "created".equals(active.get("status"))
                        && config.enabled() && config.credentialsReady() && "USD".equals(config.currency())
                        && Objects.equals(active.get("environment"),config.environment())
                        && Objects.equals(active.get("expectedMerchantId"),config.merchantId())
                        && date(active.get("payableUntil"))!=null && date(active.get("payableUntil")).after(new Date())) {
                    result.putAll(config.recoveryConfig());
                    result.put("resumeOnly",true);
                    result.put("message","仅可继续已创建的固定金额付款；新报价暂不可用");
                }
            }
        }
        return result;
    }
    private String eligibility(Map<String,Object> order) {
        if (!Objects.equals(id(order.get("merchantId")), PlatformShop.merchantId(orders))) {
            if (!config.companyCollection()) return "海外支付目前仅支持官方自营订单";
            Map<String,Object> merchant=orders.selectMerchantById(id(order.get("merchantId")));
            if (merchant==null || !"approved".equals(merchant.get("status"))) return "该店铺暂不支持海外支付";
        }
        if (!Arrays.asList("normal", "auction", "live_appraisal", "live_gift", "live_deposit", "live_gift_recharge").contains(order.get("orderType")) || ("live_gift_recharge".equals(order.get("orderType")) && (creditRefunds==null || !creditRefunds.ready() || !creditWallet.storageReady()))) return "该订单类型暂不支持海外支付";
        if (!"pending_payment".equals(order.get("status"))) return "订单无需付款";
        if (money(order.get("payAmount")).signum() <= 0) return "订单无需额外付款";
        if (!deadline(order).after(new Date())) return "订单已超过付款期限";
        return "";
    }
    private Date deadline(Map<String,Object> order) {
        Date due = date(order.get("paymentDeadline"));
        if (due != null) return due;
        Date created = date(order.get("createdAt"));
        if (created == null) throw error("订单付款期限资料不完整");
        return new Date(created.getTime() + 30 * 60 * 1000L);
    }
    public Map<String,Object> quote(Long userId, Long orderId) {
        checkoutReady();
        Map<String,Object> row = transaction(() -> {
            orders.lockOrder(orderId, userId);
            Map<String,Object> order = orders.selectOrder(orderId, userId);
            if (order == null) throw error("订单不存在或无权查看");
            String reason = eligibility(order); if (!reason.isEmpty()) throw error(reason);
            guard.requireNoPendingPayment(orderId);
            PayPalConfiguration.ExchangeRate exchange = config.exchangeRate();
            if (!config.rateFresh(exchange)) throw error("汇率报价已过期，请重新获取报价");
            BigDecimal rate = exchange.rate.setScale(10, RoundingMode.HALF_UP);
            BigDecimal amount = money(order.get("payAmount")).multiply(rate).setScale(2, RoundingMode.HALF_UP);
            if (rate.signum() <= 0 || amount.signum() <= 0 || amount.compareTo(new BigDecimal("999999999999.99")) > 0)
                throw error("兑换后的支付金额不在支持范围，请选择其他付款方式");
            Map<String,Object> p = new LinkedHashMap<>();
            p.put("paymentNo", "PP" + UUID.randomUUID().toString().replace("-", ""));
            for (String key : Arrays.asList("orderId","orderNo","userId","merchantId")) p.put(key,order.get(key));
            p.put("originalAmount", money(order.get("payAmount"))); p.put("amount",amount); p.put("currency","USD");
            p.put("rate",rate); p.put("rateUpdatedAt",Timestamp.from(exchange.updatedAt));
            p.put("expiresAt",new Date(Math.min(deadline(order).getTime(),System.currentTimeMillis()+config.quoteTtlSeconds()*1000)));
            p.put("payableUntil",deadline(order)); p.put("environment",config.environment()); p.put("expectedMerchantId",config.merchantId());
            p.put("status","quoted");
            for (String key : Arrays.asList("createRequestId","captureRequestId","refundRequestId")) p.put(key,UUID.randomUUID().toString());
            payments.insert(p); return payments.find(text(p.get("paymentNo")));
        });
        return view(row, false);
    }
    private Map<String,Object> requirePayment(String paymentNo) {
        storage();
        if (paymentNo == null || !paymentNo.matches("PP[a-f0-9]{32}")) throw error("支付单不存在");
        Map<String,Object> p = payments.find(paymentNo); if (p == null) throw error("支付单不存在"); return p;
    }
    private Map<String,Object> owned(Long userId, Long orderId, String paymentNo) {
        Map<String,Object> p = requirePayment(paymentNo);
        if (!Objects.equals(userId,id(p.get("userId"))) || !Objects.equals(orderId,id(p.get("orderId")))) throw error("支付单不存在或无权查看");
        return p;
    }
    /** All state transitions lock order first, then payment, including async notifications. */
    private <T> T locked(String paymentNo, Function<Map<String,Object>,T> work) {
        Map<String,Object> initial = requirePayment(paymentNo);
        return transaction(() -> {
            if (orders.lockOrder(id(initial.get("orderId")),id(initial.get("userId"))) == null) throw error("关联订单不存在");
            return work.apply(payments.lock(paymentNo));
        });
    }
    private boolean leased(Map<String,Object> p) { return date(p.get("leaseUntil")) != null && date(p.get("leaseUntil")).after(new Date()); }
    private void lease(Map<String,Object> p) { p.put("leaseUntil",new Date(System.currentTimeMillis()+90_000)); }
    private void save(Map<String,Object> p) { if (payments.update(p) != 1) throw error("支付状态更新失败"); }
    public Map<String,Object> create(Long userId, Long orderId, String paymentNo) {
        owned(userId,orderId,paymentNo);
        boolean send = locked(paymentNo, p -> {
            sameEnvironment(p);
            if ("created".equals(p.get("status")) || "completed".equals(p.get("status"))) return false;
            if (leased(p)) return false;
            if (!Arrays.asList("quoted","creating").contains(p.get("status"))) throw error("当前支付单不能重新创建");
            if ("quoted".equals(p.get("status"))) {
                checkoutReady();
                guard.requireNoAlipayPayment(orderId);
                if (!date(p.get("expiresAt")).after(new Date())) throw error("汇率报价已过期，请重新获取报价");
                String reason = eligibility(orders.selectOrder(orderId,userId)); if (!reason.isEmpty()) throw error(reason);
                Map<String,Object> active = guard.active(orderId);
                if (active != null && !paymentNo.equals(active.get("paymentNo"))) throw error("订单已有海外支付，请先查询结果");
                p.put("activeOrderId",orderId); p.put("status","creating");
            } else if (age(p.get("createdAt")) > REQUEST_WINDOW_MS) {
                review(p,"创建请求已超出安全重试窗口，请人工核查"); return false;
            }
            lease(p); save(p); return true;
        });
        if (send) createRemote(paymentNo);
        return view(requirePayment(paymentNo),false);
    }
    private void createRemote(String paymentNo) {
        Map<String,Object> p = requirePayment(paymentNo);
        try {
            sameEnvironment(p);
            JSONObject unit = object("reference_id",text(p.get("orderId")),"custom_id",paymentNo,"invoice_id",paymentNo,
                    "amount",amountObject(p),"payee",object("merchant_id",p.get("expectedMerchantId")));
            JSONObject body = object("intent","CAPTURE","purchase_units",Collections.singletonList(unit));
            JSONObject response = client.createOrder(body,text(p.get("createRequestId")));
            String providerId = providerId(response.getString("id"));
            locked(paymentNo, current -> {
                if (!"creating".equals(current.get("status"))) return null;
                current.put("providerOrderId",providerId); current.put("status","created"); current.put("leaseUntil",null); current.put("lastError",null); save(current); return null;
            });
        } catch (RuntimeException failure) { uncertain(paymentNo,"支付创建结果待确认，请稍后查询"); }
    }
    public Map<String,Object> capture(Long userId, Long orderId, String paymentNo, String providerOrderId) {
        owned(userId,orderId,paymentNo);
        boolean send = locked(paymentNo,p -> {
            sameEnvironment(p);
            if (!Objects.equals(p.get("providerOrderId"),providerOrderId)) throw error("PayPal订单关联不匹配");
            if ("completed".equals(p.get("status")) || "pending".equals(p.get("status")) || leased(p)) return false;
            if (!Arrays.asList("created","capturing").contains(p.get("status"))) throw error("当前支付状态不能付款");
            if ("created".equals(p.get("status"))) {
                if (!config.enabled()) throw error("海外支付已暂停，请先关闭本次支付或联系平台");
                String reason=eligibility(orders.selectOrder(orderId,userId)); if (!reason.isEmpty()) throw error(reason);
                if (!date(p.get("payableUntil")).after(new Date())) throw error("订单已超过付款期限");
                p.put("captureStartedAt",new Date()); p.put("status","capturing");
            } else if (age(p.get("captureStartedAt")) > REQUEST_WINDOW_MS) {
                review(p,"付款请求已超出安全重试窗口，请人工核查"); return false;
            }
            lease(p); save(p); return true;
        });
        if (send) captureRemote(paymentNo);
        return view(requirePayment(paymentNo),false);
    }
    private void captureRemote(String paymentNo) {
        Map<String,Object> p = requirePayment(paymentNo);
        try {
            sameEnvironment(p);
            JSONObject before = client.getOrder(text(p.get("providerOrderId")));
            validateOrder(p,before);
            if (hasCapture(before)) { inspectOrder(paymentNo,before); return; }
            requireCardAuthentication(before);
            // Neither an approval notification nor a browser return can mark a payment complete.
            if (!"APPROVED".equals(before.getString("status"))) {
                locked(paymentNo,current -> { if ("capturing".equals(current.get("status"))) { current.put("status","created"); current.put("captureStartedAt",null); current.put("leaseUntil",null); current.put("lastError","请先在PayPal完成付款授权"); save(current); } return null; });
                return;
            }
            JSONObject result = client.captureOrder(text(p.get("providerOrderId")),text(p.get("captureRequestId")));
            inspectOrder(paymentNo,result);
        } catch (VerificationFailure invalid) { markReview(paymentNo,invalid.getMessage()); }
        catch (PayPalRestClient.PayPalException declined) {
            if (Arrays.asList("INSTRUMENT_DECLINED","ORDER_NOT_APPROVED","PAYER_ACTION_REQUIRED").contains(declined.getIssue()))
                locked(paymentNo,current -> {
                    if ("capturing".equals(current.get("status")) && empty(current.get("captureId"))) {
                        current.put("status","created"); current.put("captureStartedAt",null); current.put("leaseUntil",null);
                        current.put("lastError","付款方式未获批准，请重新授权或关闭本次支付"); save(current);
                    }
                    return null;
                });
            else uncertain(paymentNo,"付款结果待确认，请勿重复付款");
        }
        catch (RuntimeException failure) { uncertain(paymentNo,"付款结果待确认，请勿重复付款"); }
    }
    public Map<String,Object> abandon(Long userId, Long orderId, String paymentNo) {
        owned(userId,orderId,paymentNo);
        locked(paymentNo,p -> {
            if ("closed".equals(p.get("status"))) return null;
            if (!Arrays.asList("quoted","created").contains(p.get("status")) || p.get("captureStartedAt") != null || leased(p))
                throw error("付款结果正在确认，暂不能关闭，请稍后查询");
            p.put("status","closed"); p.put("activeOrderId",null); p.put("leaseUntil",null); save(p); return null;
        });
        return view(requirePayment(paymentNo),false);
    }
    public Map<String,Object> status(Long userId, Long orderId, String paymentNo) { return view(owned(userId,orderId,paymentNo),false); }
    public List<Map<String,Object>> list(Map<String,Object> query) {
        List<Map<String,Object>> rows=payments.list(query);
        // Preserve PageHelper's list instance and pagination metadata.
        for (int i=0;i<rows.size();i++) rows.set(i,view(rows.get(i),false));
        return rows;
    }
    public Map<String,Object> detail(String paymentNo) { return view(requirePayment(paymentNo),true); }
    public Map<String,Object> reconcile(String paymentNo) {
        Map<String,Object> p = requirePayment(paymentNo); sameEnvironment(p);
        if (TERMINAL.contains(p.get("status")) || "quoted".equals(p.get("status"))) return view(p,true);
        if (leased(p)) return view(p,true);
        boolean run=locked(paymentNo,current -> { if (leased(current)) return false; lease(current); current.put("lastReconciledAt",new Date()); save(current); return true; });
        if (!run) return view(requirePayment(paymentNo),true);
        p=requirePayment(paymentNo);
        try {
            if ("refund_pending".equals(p.get("status"))) refundRemote(paymentNo);
            else if (empty(p.get("providerOrderId"))) {
                if ("creating".equals(p.get("status")) && age(p.get("createdAt")) <= REQUEST_WINDOW_MS) createRemote(paymentNo);
                else markReview(paymentNo,"支付创建结果无法自动确认，请人工核查");
            } else {
                JSONObject remote=client.getOrder(text(p.get("providerOrderId")));
                validateOrder(p,remote);
                if (hasCapture(remote)) inspectOrder(paymentNo,remote);
                else if ("capturing".equals(p.get("status"))) {
                    if (age(p.get("captureStartedAt")) <= REQUEST_WINDOW_MS) captureRemote(paymentNo);
                    else markReview(paymentNo,"付款结果无法自动确认，请人工核查");
                } else locked(paymentNo,current -> {
                    if ("created".equals(current.get("status")) && !date(current.get("payableUntil")).after(new Date())) {
                        current.put("status","closed"); current.put("activeOrderId",null);
                    }
                    current.put("leaseUntil",null); save(current); return null;
                });
            }
        } catch (VerificationFailure invalid) { markReview(paymentNo,invalid.getMessage()); }
        catch (RuntimeException failure) { uncertain(paymentNo,"支付状态暂无法核实，请稍后查询"); }
        return view(requirePayment(paymentNo),true);
    }
    private void validateOrder(Map<String,Object> p, JSONObject remote) {
        verify(Objects.equals(p.get("providerOrderId"),remote.getString("id")),"支付订单关联异常");
        JSONArray units=remote.getJSONArray("purchase_units");
        verify(units != null && units.size()==1,"支付订单明细异常");
        JSONObject unit=units.getJSONObject(0);
        verify(Objects.equals(p.get("paymentNo"),unit.getString("custom_id"))
                && text(p.get("orderId")).equals(unit.getString("reference_id")),"支付订单归属异常");
        validateMoney(p,unit.getJSONObject("amount"));
        JSONObject payee=unit.getJSONObject("payee");
        verify(payee!=null && Objects.equals(p.get("expectedMerchantId"),payee.getString("merchant_id")),"支付收款账户异常");
    }
    private void validateMoney(Map<String,Object> p, JSONObject amount) {
        verify(amount!=null && Objects.equals(p.get("currency"),amount.getString("currency_code")),"支付币种不匹配");
        try { verify(money(p.get("amount")).compareTo(new BigDecimal(amount.getString("value")))==0,"支付金额不匹配"); }
        catch (NumberFormatException|NullPointerException failure) { throw new VerificationFailure("支付金额格式异常"); }
    }
    static void requireCardAuthentication(JSONObject order) {
        JSONObject source=order.getJSONObject("payment_source");
        if (source==null) return;
        List<JSONObject> cards=new ArrayList<>();
        if (source.getJSONObject("card")!=null) cards.add(source.getJSONObject("card"));
        JSONObject google=source.getJSONObject("google_pay");
        if (google!=null && google.getJSONObject("card")!=null) cards.add(google.getJSONObject("card"));
        for (JSONObject card:cards) {
            JSONObject authentication=card.getJSONObject("authentication_result");
            if (authentication==null) continue;
            JSONObject secure=authentication.getJSONObject("three_d_secure");
            if ("NO".equals(authentication.getString("liability_shift"))
                    || (secure!=null && Arrays.asList("N","R","C").contains(secure.getString("authentication_status"))))
                throw new PayPalRestClient.PayPalException(422,"","PAYER_ACTION_REQUIRED");
        }
    }
    private boolean hasCapture(JSONObject remote) {
        JSONArray units=remote.getJSONArray("purchase_units");
        if (units==null || units.size()!=1) return false;
        JSONObject payment=units.getJSONObject(0).getJSONObject("payments");
        return payment!=null && payment.getJSONArray("captures")!=null && !payment.getJSONArray("captures").isEmpty();
    }
    private void inspectOrder(String paymentNo, JSONObject remote) {
        Map<String,Object> p=requirePayment(paymentNo); validateOrder(p,remote);
        JSONArray captures=remote.getJSONArray("purchase_units").getJSONObject(0).getJSONObject("payments").getJSONArray("captures");
        verify(captures!=null && captures.size()==1,"支付扣款明细异常，请人工核查");
        JSONObject capture=captures.getJSONObject(0); validateMoney(p,capture.getJSONObject("amount"));
        JSONObject capturePayee=capture.getJSONObject("payee");
        if (capturePayee!=null) verify(Objects.equals(p.get("expectedMerchantId"),capturePayee.getString("merchant_id")),"扣款收款账户不匹配");
        if (capture.containsKey("custom_id")) verify(Objects.equals(p.get("paymentNo"),capture.getString("custom_id")),"扣款业务关联异常");
        if (capture.containsKey("invoice_id")) verify(Objects.equals(p.get("paymentNo"),capture.getString("invoice_id")),"扣款凭证关联异常");
        JSONObject captureExtra=capture.getJSONObject("supplementary_data"), captureRelated=captureExtra==null?null:captureExtra.getJSONObject("related_ids");
        if (captureRelated!=null && captureRelated.containsKey("order_id")) verify(Objects.equals(p.get("providerOrderId"),captureRelated.getString("order_id")),"扣款订单关联异常");
        String captureId=providerId(capture.getString("id")), state=capture.getString("status");
        verify(empty(p.get("captureId")) || captureId.equals(p.get("captureId")),"支付交易号不匹配");
        locked(paymentNo,current -> {
            verify(empty(current.get("captureId")) || captureId.equals(current.get("captureId")),"支付交易号不匹配");
            current.put("captureId",captureId); save(current); return null;
        }); // Durable provider identity survives a subsequent accounting rollback.
        if (creditRefunds!=null && creditRefunds.isRecharge(paymentNo) && Arrays.asList("completed","refunded","review").contains(p.get("status"))) { creditRefunds.observe(paymentNo,remote); return; }
        if ("COMPLETED".equals(state)) {
            locked(paymentNo,current -> {
                if ("completed".equals(current.get("status")) || "refund_pending".equals(current.get("status")) || "refunded".equals(current.get("status"))) { current.put("leaseUntil",null); save(current); return null; }
                current.put("captureId",captureId);
                if (payments.riskEvent(current)!=null) { review(current,"到账交易已有退款或争议通知，请人工核查"); return null; }
                if (!Arrays.asList("capturing","pending").contains(current.get("status")) || current.get("captureStartedAt")==null) {
                    review(current,"收到未授权或已关闭支付的到账记录，请人工核查"); return null;
                }
                Map<String,Object> order=orders.selectOrder(id(current.get("orderId")),id(current.get("userId")));
                Map<String,Object> risk=payments.risk(id(current.get("orderId")));
                if (!"pending_payment".equals(order.get("status")) || money(order.get("payAmount")).compareTo(money(current.get("originalAmount")))!=0
                        || !Objects.equals(id(order.get("merchantId")),id(current.get("merchantId")))
                        || (risk!=null && !paymentNo.equals(risk.get("paymentNo")))) {
                    review(current,"订单已变化但PayPal已到账，请人工核查退款"); return null;
                }
                Map<String,Object> ledger=new HashMap<>(); ledger.put("paymentNo",paymentNo); ledger.put("orderId",current.get("orderId")); ledger.put("userId",current.get("userId"));
                ledger.put("channel","paypal"); ledger.put("amount",current.get("originalAmount")); ledger.put("status","pending");
                if (orders.selectPaymentByNo(paymentNo)!=null) throw error("支付账本已有记录，请人工核查");
                orders.insertPayment(ledger);
                if (orders.markPaymentSuccess(paymentNo,captureId,"paypal verified capture")!=1
                        || orders.updateOrderStatus(id(current.get("orderId")),"pending_payment","pending_shipment","paid_at",number(order.get("version")))!=1)
                    throw error("支付确认状态冲突");
                DepositSettlement.onOrder(orders,order,"paid");
                if (com.ruoyi.auction.live.LiveGiftWallet.ORDER_TYPE.equals(order.get("orderType"))) creditWallet.creditConfirmed(order,paymentNo);
                current.put("status","completed"); current.put("capturedAt",new Date()); current.put("leaseUntil",null); current.put("lastError",null); save(current); return null;
            });
        } else if ("PENDING".equals(state)) locked(paymentNo,current -> {
            if (TERMINAL.contains(current.get("status")) || "refund_pending".equals(current.get("status"))) return null;
            if (Arrays.asList("capturing","pending").contains(current.get("status"))) { current.put("captureId",captureId); current.put("status","pending"); current.put("leaseUntil",null); save(current); }
            else review(current,"出现待确认的额外扣款，请人工核查"); return null;
        });
        else markReview(paymentNo,"PayPal扣款状态发生变化，请人工核查");
    }
    public Map<String,Object> refund(String paymentNo,String reason,String operator) {
        if (reason==null || reason.trim().length()<4 || reason.length()>255) throw error("请填写4至255字的退款原因");
        boolean send=locked(paymentNo,p -> {
            sameEnvironment(p);
            if ("refunded".equals(p.get("status")) || "refund_pending".equals(p.get("status"))) return false;
            if (!canRefund(p)) throw error("仅支持真实付款成功且未发货、未结算、未发生争议的订单全额原路退款");
            Map<String,Object> order=orders.selectOrder(id(p.get("orderId")),id(p.get("userId")));
            // A deposit still backs live bids; only its own settlement may return the money.
            if ("live_deposit".equals(order.get("orderType")) && !"live-deposit".equals(operator)) throw error("保证金由竞拍结算自动原路退回，不能单独退款");
            orders.lockOrderSettlement(id(p.get("orderId")));
            if (orders.updateOrderStatus(id(p.get("orderId")),text(order.get("status")),"refunding",null,number(order.get("version")))!=1) throw error("订单状态已变化");
            p.put("status","refund_pending"); p.put("refundStartedAt",new Date()); p.put("refundReason",reason.trim()); p.put("refundOperator",operator); lease(p); save(p); return true;
        });
        if (send) refundRemote(paymentNo);
        return view(requirePayment(paymentNo),true);
    }
    private boolean canRefund(Map<String,Object> p) {
        if (!"completed".equals(p.get("status")) || empty(p.get("captureId")) || p.get("capturedAt")==null) return false;
        if (payments.riskEvent(p)!=null) return false;
        Map<String,Object> order=orders.selectOrder(id(p.get("orderId")),id(p.get("userId")));
        if (order==null || !Arrays.asList("pending_shipment","paid").contains(order.get("status"))) return false;
        // This read becomes a lock when called inside refund's transaction.
        Map<String,Object> settlement=orders.lockOrderSettlement(id(p.get("orderId")));
        return settlement!=null && "pending".equals(settlement.get("status"));
    }
    private void refundRemote(String paymentNo) {
        Map<String,Object> p=requirePayment(paymentNo);
        try {
            sameEnvironment(p); JSONObject response;
            if (!empty(p.get("refundId"))) response=client.getRefund(text(p.get("refundId")));
            else {
                if (age(p.get("refundStartedAt"))>REQUEST_WINDOW_MS) { markReview(paymentNo,"退款请求超出安全重试窗口，请人工核查"); return; }
                response=client.refundCapture(text(p.get("captureId")),object("amount",amountObject(p)),text(p.get("refundRequestId")));
            }
            validateMoney(p,response.getJSONObject("amount"));
            String refundId=providerId(response.getString("id"));
            verify(empty(p.get("refundId")) || refundId.equals(p.get("refundId")),"退款交易号不匹配");
            locked(paymentNo,current -> {
                if ("refund_pending".equals(current.get("status"))) { current.put("refundId",refundId); save(current); }
                return null;
            });
            if ("COMPLETED".equals(response.getString("status"))) completeRefund(paymentNo,refundId);
            else if ("PENDING".equals(response.getString("status"))) locked(paymentNo,current -> {
                if ("refund_pending".equals(current.get("status"))) { current.put("refundId",refundId); current.put("leaseUntil",null); save(current); } return null;
            });
            else markReview(paymentNo,"原路退款未完成，请人工核查");
        } catch (VerificationFailure invalid) { markReview(paymentNo,invalid.getMessage()); }
        catch (RuntimeException failure) { uncertain(paymentNo,"原路退款结果待确认，请勿重复退款"); }
    }
    private void completeRefund(String paymentNo,String refundId) {
        locked(paymentNo,p -> {
            if ("refunded".equals(p.get("status"))) return null;
            if (!"refund_pending".equals(p.get("status"))) { review(p,"退款已完成，内部账本需人工核查"); return null; }
            Map<String,Object> order=orders.selectOrder(id(p.get("orderId")),id(p.get("userId")));
            Map<String,Object> settlement=orders.lockOrderSettlement(id(p.get("orderId")));
            if (!"refunding".equals(order.get("status")) || settlement==null || !"pending".equals(settlement.get("status"))) {
                review(p,"退款已完成，但订单或结算状态异常，请人工核查"); return null;
            }
            if (orders.updateOrderStatus(id(p.get("orderId")),"refunding","refunded",null,number(order.get("version")))!=1
                    || payments.refundLegacyPayment(paymentNo)!=1) throw error("退款记账状态冲突");
            restoreDeposit(order,paymentNo);
            for (Map<String,Object> item:orders.selectOrderItems(id(p.get("orderId"))))
                ProductSkus.restore(orders, item);
            if (orders.cancelOrderSettlement(id(p.get("orderId")))!=1) throw error("退款结算取消失败");
            p.put("status","refunded"); p.put("refundId",refundId); p.put("refundedAt",new Date()); p.put("activeOrderId",null); p.put("leaseUntil",null); p.put("lastError",null); save(p); return null;
        });
    }
    private void restoreDeposit(Map<String,Object> order,String paymentNo) {
        if (!"auction".equals(order.get("orderType"))) return;
        Map<String,Object> deposit=orders.selectDeposit(id(order.get("auctionId")),id(order.get("userId")));
        if (deposit==null) throw error("退款保证金记录缺失，请人工核查");
        String status=text(deposit.get("status"));
        if ("released".equals(status)) return; // Paid-event rules already returned this balance.
        Long paidDeposit=DepositSettlement.paidOrder(deposit.get("acceptedRules"));
        if (paidDeposit!=null) {
            if ("frozen".equals(status)) {
                if (orders.updateDepositStatus(id(deposit.get("depositId")),"frozen","released")!=1 || !DepositSettlement.refundPaid(orders,deposit,"中拍订单已退款，保证金原路退回")) throw error("退款保证金释放失败");
            } else if ("applied".equals(status) || "deducted".equals(status)) {
                // The deposit order already closed, so its channel refund needs a person; nothing is credited to the wallet.
                if (orders.updateDepositStatus(id(deposit.get("depositId")),status,"refunded")!=1) throw error("保证金退回失败");
                orders.flagDepositOrder(paidDeposit,"中拍订单已退款，已抵扣的保证金需财务原路退回");
            } else throw error("保证金需人工核查后处理退款账本");
            return;
        }
        BigDecimal amount;
        if ("frozen".equals(status)) {
            amount=money(deposit.get("amount"));
            if (orders.updateDepositStatus(id(deposit.get("depositId")),"frozen","released")!=1
                    || orders.releaseFrozenBalance(id(order.get("userId")),amount)!=1) throw error("退款保证金释放失败");
        } else if ("applied".equals(status) || "deducted".equals(status)) {
            amount=money(order.get("discountAmount"));
            if (amount.signum()<0 || amount.compareTo(money(deposit.get("amount")))>0 || money(deposit.get("forfeitedAmount")).signum()>0)
                throw error("退款保证金抵扣记录异常");
            Map<String,Object> user=orders.lockUserBalanceById(id(order.get("userId")));
            BigDecimal before=money(user.get("balance")), after=before.add(amount);
            if (after.compareTo(new BigDecimal("999999999999.99"))>0
                    || orders.updateDepositStatus(id(deposit.get("depositId")),status,"refunded")!=1
                    || orders.adjustUserBalance(id(order.get("userId")),before,after,number(user.get("version")))!=1) throw error("保证金退回失败");
        } else throw error("保证金需人工核查后处理退款账本");
        Map<String,Object> tx=new HashMap<>(); tx.put("txNo","PDR"+paymentNo); tx.put("userId",order.get("userId")); tx.put("txType","deposit_release"); tx.put("direction","frozen".equals(status)?"unfreeze":"income");
        tx.put("amount",amount); tx.put("balanceAfter",orders.selectUserById(id(order.get("userId"))).get("balance"));
        tx.put("relatedType","order"); tx.put("relatedId",order.get("orderId")); tx.put("remark","PayPal原路退还尾款，站内保证金单独退回");
        if (orders.insertWalletTx(tx)!=1) throw error("保证金退款流水写入失败");
    }
    public void webhook(String payload,Map<String,String> headers) {
        storage();
        if (!client.verifyWebhook(payload,headers)) throw new ServiceException("PayPal通知验签失败",401);
        JSONObject event=JSON.parseObject(payload);
        String eventId=event.getString("id"), type=event.getString("event_type");
        if (eventId==null || !eventId.matches("[A-Za-z0-9-]{1,100}") || type==null || type.length()>100) throw error("支付通知格式异常");
        Map<String,Object> row=new HashMap<>(); row.put("environment",config.environment()); row.put("eventId",eventId); row.put("eventType",type); row.put("payload",payload);
        payments.insertEvent(row); // Durable acknowledgment; duplicate events are handled idempotently.
        if (type.startsWith("CUSTOMER.DISPUTE.") || type.contains("REVERSED") || type.contains("DENIED") || "PAYMENT.CAPTURE.DECLINED".equals(type)) {
            try { handleEvent(row); row.put("status","processed"); row.put("lastError",null); payments.updateEvent(row); }
            catch (RuntimeException deferred) { /* Persisted for retry; do not acknowledge away unmatched risk. */ }
        }
    }
    @Scheduled(fixedDelay=60000L, initialDelay=45000L)
    public void reconcileDue() {
        if (!guard.storageReady() || !config.credentialsReady()) return;
        for (Map<String,Object> event:payments.pendingEvents(config.environment())) {
            if (!config.environment().equals(event.get("environment"))) continue;
            try { handleEvent(event); event.put("status","processed"); event.put("lastError",null); }
            catch (RuntimeException failure) { event.put("status","pending"); event.put("lastError","通知待核查，请稍后重试"); }
            payments.updateEvent(event);
        }
        for (Map<String,Object> p:payments.due(config.environment())) {
            if (!config.environment().equals(p.get("environment"))) continue;
            try { reconcile(text(p.get("paymentNo"))); } catch (RuntimeException ignored) { /* next bounded retry */ }
        }
    }
    private void handleEvent(Map<String,Object> event) {
        JSONObject body=JSON.parseObject(text(event.get("payload"))), resource=body.getJSONObject("resource");
        if (resource==null) return;
        String type=text(event.get("eventType"));
        JSONObject extra=resource.getJSONObject("supplementary_data"), related=extra==null?null:extra.getJSONObject("related_ids");
        String orderId=related==null?null:related.getString("order_id");
        String captureId=related==null?null:related.getString("capture_id");
        if (captureId==null && resource.getJSONArray("links")!=null) for (Object entry:resource.getJSONArray("links")) {
            if (!(entry instanceof JSONObject) || !"up".equals(((JSONObject)entry).getString("rel"))) continue;
            String href=((JSONObject)entry).getString("href");
            if (href==null) continue;
            java.util.regex.Matcher match=java.util.regex.Pattern.compile("^https://api(?:-m)?\\.(?:sandbox\\.)?paypal\\.com/v2/payments/captures/([A-Za-z0-9-]{5,100})$").matcher(href);
            if (match.matches()) captureId=match.group(1); // Extract identity only; never request a webhook URL.
        }
        if (captureId==null && type.startsWith("PAYMENT.CAPTURE.") && !type.endsWith("REFUNDED") && !type.endsWith("REVERSED")) captureId=resource.getString("id");
        Map<String,Object> p=payments.byProvider(text(event.get("environment")),orderId,captureId,resource.getString("custom_id"));
        if (p==null && type.startsWith("CUSTOMER.DISPUTE.")) {
            boolean unresolved=false,matched=false;
            JSONArray transactions=resource.getJSONArray("disputed_transactions");
            if (transactions!=null) for (Object item:transactions) if (item instanceof JSONObject) {
                Map<String,Object> found=payments.byProvider(text(event.get("environment")),null,((JSONObject)item).getString("seller_transaction_id"),null);
                if (found!=null) { markReview(text(found.get("paymentNo")),"PayPal交易发生争议，请人工核查"); matched=true; }
                else unresolved=true;
            }
            if (unresolved || !matched) throw error("争议通知尚未关联本地支付");
            return;
        }
        if (p==null) {
            if (type.startsWith("PAYMENT.")) throw error("通知尚未关联本地支付");
            return;
        }
        if (type.equals("PAYMENT.CAPTURE.REFUNDED") && creditRefunds!=null && creditRefunds.isRecharge(text(p.get("paymentNo"))) && creditRefunds.notice(p,resource)) return;
        if (type.contains("REVERSED") || type.contains("DENIED") || "PAYMENT.CAPTURE.DECLINED".equals(type) || type.startsWith("CUSTOMER.DISPUTE.")) markReview(text(p.get("paymentNo")),"PayPal交易状态异常，请人工核查");
        else if (type.equals("PAYMENT.CAPTURE.REFUNDED") && !Arrays.asList("refund_pending","refunded").contains(p.get("status")))
            markReview(text(p.get("paymentNo")),"检测到外部退款，请人工核对订单和账本");
        else if (type.startsWith("PAYMENT.")) reconcile(text(p.get("paymentNo")));
        // CHECKOUT.ORDER.APPROVED never initiates a capture.
    }
    private void review(Map<String,Object> p,String reason) {
        p.put("status","review");
        Map<String,Object> active=payments.active(id(p.get("orderId")));
        p.put("activeOrderId",active==null || p.get("paymentNo").equals(active.get("paymentNo"))?p.get("orderId"):null);
        p.put("lastError",reason); p.put("leaseUntil",null); save(p);
    }
    private void markReview(String paymentNo,String reason) { locked(paymentNo,p -> { if (!"refunded".equals(p.get("status"))) review(p,reason); return null; }); }
    private void uncertain(String paymentNo,String reason) { locked(paymentNo,p -> { p.put("lastError",reason); p.put("leaseUntil",null); save(p); return null; }); }
    private Map<String,Object> view(Map<String,Object> p,boolean admin) {
        Map<String,Object> result=new LinkedHashMap<>();
        for (String key:Arrays.asList("paymentNo","orderId","orderNo","originalAmount","amount","currency","rate","rateUpdatedAt","expiresAt","payableUntil","status","providerOrderId","captureId","refundId","createdAt","updatedAt","capturedAt","refundedAt")) {
            Object value=p.get(key); result.put(key,(value instanceof Date || value instanceof LocalDateTime)?date(value).toInstant().toString():value);
        }
        result.put("originalCurrency","CNY"); result.put("fxSource","平台配置汇率"); result.put("serverNow",Instant.now().toString());
        result.put("paid","completed".equals(p.get("status"))); result.put("refunded","refunded".equals(p.get("status")));
        result.put("message",text(p.get("lastError"))); result.put("canRefund",admin && canRefund(p));
        if (admin) { result.put("refundReason",p.get("refundReason")); result.put("refundOperator",p.get("refundOperator")); result.put("environment",p.get("environment")); }
        return result;
    }
    private static JSONObject amountObject(Map<String,Object> p) { return object("currency_code",p.get("currency"),"value",money(p.get("amount")).setScale(2).toPlainString()); }
    private static JSONObject object(Object... pairs) { JSONObject result=new JSONObject(); for(int i=0;i<pairs.length;i+=2) result.put((String)pairs[i],pairs[i+1]); return result; }
    private static String text(Object value) { return value==null?"":String.valueOf(value); }
    private static boolean empty(Object value) { return text(value).isEmpty(); }
    private static Long id(Object value) { return value==null?null:Long.valueOf(text(value)); }
    private static int number(Object value) { return value==null?0:Integer.parseInt(text(value)); }
    private static BigDecimal money(Object value) { return value==null?BigDecimal.ZERO:new BigDecimal(text(value)); }
    // MyBatis Map DATETIME values are LocalDateTime with MySQL Connector/J 8.
    // Match the configured database serverTimezone explicitly; the browser/OS zone is irrelevant.
    static Date date(Object value) {
        if (value instanceof Date) return (Date)value;
        if (value instanceof LocalDateTime) return Date.from(((LocalDateTime)value).atZone(ZoneId.of("Asia/Shanghai")).toInstant());
        return null;
    }
    private static long age(Object value) { Date date=date(value); return date==null?Long.MAX_VALUE:System.currentTimeMillis()-date.getTime(); }
    private static String providerId(String value) { verify(value!=null && value.matches("[A-Za-z0-9-]{5,100}"),"支付提供方返回无效交易号"); return value; }
    private static ServiceException error(String text) { return new ServiceException(text); }
    private static void verify(boolean valid,String message) { if (!valid) throw new VerificationFailure(message); }
    private static final class VerificationFailure extends RuntimeException { VerificationFailure(String message) { super(message); } }
}
