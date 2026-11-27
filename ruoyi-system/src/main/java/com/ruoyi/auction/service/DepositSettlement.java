package com.ruoyi.auction.service;

import java.math.*;
import java.util.*;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** Called only inside the order/admin transaction; compare-and-set status prevents duplicate money movements. */
public final class DepositSettlement
{
    private DepositSettlement() { }
    public static void cancelAuction(AuctionMapper mapper, Long auctionId)
    {
        for (Map<String, Object> d : mapper.selectAuctionDeposits(auctionId))
        {
            Long depositId = Long.valueOf(String.valueOf(d.get("depositId"))), userId = Long.valueOf(String.valueOf(d.get("userId")));
            BigDecimal amount = new BigDecimal(String.valueOf(d.get("amount")));
            if (mapper.updateDepositStatus(depositId, "frozen", "released") != 1) continue;
            if (refundPaid(mapper, d, "拍卖取消或流拍，保证金原路退回")) continue;
            if (mapper.releaseFrozenBalance(userId, amount) != 1) throw new ServiceException("取消拍卖退还保证金失败，未完成操作");
            ledger(mapper, userId, auctionId, amount, "deposit_release", "unfreeze", "拍卖取消，保证金全额退还");
        }
    }
    public static void onOrder(AuctionMapper mapper, Map<String, Object> order, String event)
    {
        Map<String, Object> rules = TradeTerms.read(order.get("auctionRules"));
        if (rules.isEmpty()) return; // Never change the agreement on legacy auctions.
        if (AuctionTradeRules.offsetsPayment(rules) && "paid".equals(event))
        {
            applyPayment(mapper, order);
            return;
        }
        Long auctionId = Long.valueOf(String.valueOf(order.get("auctionId")));
        Long userId = Long.valueOf(String.valueOf(order.get("userId")));
        for (Map<String, Object> d : mapper.selectAuctionDeposits(auctionId))
        {
            if (!userId.equals(Long.valueOf(String.valueOf(d.get("userId"))))) continue;
            Long depositId = Long.valueOf(String.valueOf(d.get("depositId")));
            if ("cancelled".equals(event))
            {
                Map<String,Object> accepted = TradeTerms.read(d.get("acceptedRules"));
                if ("live".equals(rules.get("channel")) && "automatic".equals(rules.get("penaltyMode"))
                        && "live".equals(accepted.get("channel")) && "automatic".equals(accepted.get("penaltyMode")))
                {
                    BigDecimal amount = new BigDecimal(String.valueOf(d.get("amount")));
                    if (mapper.forfeitLiveDeposit(depositId) != 1) continue;
                    if (paidOrder(accepted) != null) { settlePaid(mapper, paidOrder(accepted), "forfeited"); continue; }
                    if (mapper.deductFrozenBalance(userId, amount) != 1) throw new ServiceException("直播竞拍违约保证金处理失败");
                    ledger(mapper, userId, auctionId, amount, "deposit_deduct", "expense", "按参拍时确认的直播规则处理取消或超时未付订单 " + order.get("orderNo"));
                    continue;
                }
                mapper.markDepositReview(depositId, "成交后订单取消或超时未付，待核验原因；未自动扣罚");
                continue;
            }
            if (!event.equals(rules.get("refundAt"))) continue;
            BigDecimal amount = new BigDecimal(String.valueOf(d.get("amount")));
            if (mapper.updateDepositStatus(depositId, "frozen", "released") == 0) continue;
            if (refundPaid(mapper, d, "按成交规则原路退回保证金")) continue;
            if (mapper.releaseFrozenBalance(userId, amount) != 1) throw new ServiceException("保证金退款失败，请联系平台核查");
            ledger(mapper, userId, auctionId, amount, "deposit_release", "unfreeze", "按成交规则退还保证金，不抵扣货款");
        }
    }
    private static void applyPayment(AuctionMapper mapper, Map<String, Object> order)
    {
        Long auctionId = Long.valueOf(String.valueOf(order.get("auctionId")));
        Long userId = Long.valueOf(String.valueOf(order.get("userId")));
        for (Map<String, Object> d : mapper.selectAuctionDeposits(auctionId))
        {
            if (!userId.equals(Long.valueOf(String.valueOf(d.get("userId"))))) continue;
            BigDecimal amount = new BigDecimal(String.valueOf(d.get("amount")));
            BigDecimal applied = new BigDecimal(String.valueOf(order.get("discountAmount")));
            if (!AuctionTradeRules.offsetsPayment(d.get("acceptedRules")) || applied.signum() < 0 || applied.compareTo(amount) > 0)
                throw new ServiceException("订单保证金抵扣记录异常，未完成扣款");
            if (mapper.updateDepositStatus(Long.valueOf(String.valueOf(d.get("depositId"))), "frozen", "applied") != 1)
                throw new ServiceException("保证金状态已变化，未重复扣款");
            Long paid = paidOrder(d.get("acceptedRules"));
            if (paid != null)
            {
                settlePaid(mapper, paid, "applied");
                // Channels refund in full only, and lots reject deposits above the start price, so this needs a person.
                if (amount.compareTo(applied) > 0) mapper.flagDepositOrder(paid, "抵扣货款后多出" + amount.subtract(applied) + "元，需财务原路退回");
                return;
            }
            if (applied.signum() > 0)
            {
                if (mapper.deductFrozenBalance(userId, applied) != 1) throw new ServiceException("保证金抵扣失败，未完成付款");
                ledger(mapper, userId, auctionId, applied, "deposit_apply", "expense", "中标保证金转为订单货款 " + order.get("orderNo"));
            }
            BigDecimal surplus = amount.subtract(applied);
            if (surplus.signum() > 0)
            {
                if (mapper.releaseFrozenBalance(userId, surplus) != 1) throw new ServiceException("超出货款的保证金退还失败");
                ledger(mapper, userId, auctionId, surplus, "deposit_release", "unfreeze", "结清订单，退回超出货款的保证金");
            }
            return;
        }
        Map<String, Object> prior = mapper.selectDeposit(auctionId, userId);
        if (prior == null || !"applied".equals(prior.get("status"))) throw new ServiceException("缺少可抵扣的保证金，未完成付款");
    }
    public static void resolve(AuctionMapper mapper, Map<String, Object> record, String action, String reason, String operator)
    {
        if (!"review".equals(record.get("status"))) throw new ServiceException("保证金已处理，请刷新");
        if (!Arrays.asList("refund_deposit", "forfeit_deposit").contains(action)) throw new ServiceException("不支持的保证金操作");
        if (reason == null || reason.trim().length() < 4 || reason.length() > 500) throw new ServiceException("请填写核验结果、依据及申诉处理说明（4至500字）");
        Map<String, Object> rules = TradeTerms.read(record.get("acceptedRules"));
        if (rules.isEmpty()) throw new ServiceException("缺少买家确认的规则，不允许据此扣罚");
        BigDecimal amount = new BigDecimal(String.valueOf(record.get("amount")));
        BigDecimal forfeited = "forfeit_deposit".equals(action)
                ? amount.multiply(new BigDecimal(String.valueOf(rules.get("penaltyPercent")))).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        if (forfeited.signum() < 0 || forfeited.compareTo(amount) > 0) throw new ServiceException("规则中的扣罚金额异常");
        Long paid = paidOrder(rules);
        Map<String, Object> command = new HashMap<>();
        command.put("depositId", record.get("depositId")); command.put("status", forfeited.signum() > 0 ? "deducted" : "released");
        command.put("forfeitedAmount", forfeited); command.put("reason", reason.trim()); command.put("reviewedBy", operator);
        if (mapper.resolveDepositReview(command) != 1) throw new ServiceException("保证金状态已变化，未重复扣退");
        if (paid != null)
        {
            if (forfeited.signum() > 0)
            {
                settlePaid(mapper, paid, "forfeited");
                // Channels refund in full only, so the part the rules return needs a person.
                if (forfeited.compareTo(amount) < 0) mapper.flagDepositOrder(paid, "按规则扣罚" + forfeited + "元，其余" + amount.subtract(forfeited) + "元需财务原路退回");
            }
            else if (mapper.queueDepositRefund(paid, "保证金审核退回：" + (reason.length() > 200 ? reason.substring(0, 200) : reason)) != 1) throw new ServiceException("保证金原路退款登记失败");
            return;
        }
        Long userId = Long.valueOf(String.valueOf(record.get("userId"))), auctionId = Long.valueOf(String.valueOf(record.get("auctionId")));
        if (forfeited.signum() > 0)
        {
            if (mapper.deductFrozenBalance(userId, forfeited) != 1) throw new ServiceException("保证金扣罚失败");
            ledger(mapper, userId, auctionId, forfeited, "deposit_deduct", "expense", "人工核验扣罚：" + reason);
        }
        BigDecimal returned = amount.subtract(forfeited);
        if (returned.signum() > 0)
        {
            if (mapper.releaseFrozenBalance(userId, returned) != 1) throw new ServiceException("保证金退还失败");
            ledger(mapper, userId, auctionId, returned, "deposit_release", "unfreeze", "保证金审核退还：" + reason);
        }
    }
    /** Deposits paid through checkout hold no wallet money; depositOrderId is stamped on them when the payment is confirmed. */
    public static Long paidOrder(Object acceptedRules)
    {
        Object order = TradeTerms.read(acceptedRules).get("depositOrderId");
        return order == null ? null : Long.valueOf(String.valueOf(order));
    }
    /** True when this deposit returns through its original payment route; the caller has already moved it to released. */
    public static boolean refundPaid(AuctionMapper mapper, Map<String, Object> deposit, String reason)
    {
        Long paid = paidOrder(deposit.get("acceptedRules"));
        if (paid == null) return false;
        if (mapper.queueDepositRefund(paid, reason) != 1) throw new ServiceException("保证金原路退款登记失败，未完成操作");
        return true;
    }
    /** The deposit's cash stays with the platform; the sale's own order carries any seller credit, so this order earns nothing. */
    private static void settlePaid(AuctionMapper mapper, Long orderId, String status)
    {
        if (mapper.settleDepositOrder(orderId, status) != 1 || mapper.completeDepositOrder(orderId) != 1 || mapper.cancelOrderSettlement(orderId) != 1)
            throw new ServiceException("保证金订单状态异常，未完成操作");
    }
    private static void ledger(AuctionMapper mapper, Long userId, Long auctionId, BigDecimal amount, String type, String direction, String remark)
    {
        Map<String, Object> tx = new HashMap<>();
        tx.put("txNo", "TX" + UUID.randomUUID().toString().replace("-", ""));
        tx.put("userId", userId); tx.put("txType", type); tx.put("direction", direction); tx.put("amount", amount);
        tx.put("balanceAfter", mapper.selectUserById(userId).get("balance")); tx.put("relatedType", "auction"); tx.put("relatedId", auctionId);
        tx.put("remark", remark.length() > 240 ? remark.substring(0,240) : remark); mapper.insertWalletTx(tx);
    }
}
