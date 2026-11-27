package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;

/** 自动开始/结算拍卖，并处理超时订单。 */
@Service
public class AuctionLifecycleService
{
    private static final Logger log = LoggerFactory.getLogger(AuctionLifecycleService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private AuctionMapper mapper;

    @Autowired
    private PayPalOrderGuard paypalGuard;

    @Autowired(required=false)
    private com.ruoyi.auction.live.LiveAuctionGuard liveAuctionGuard;

    @Scheduled(fixedDelay = 30000L, initialDelay = 15000L)
    @Transactional(rollbackFor = Exception.class)
    public void advanceAuctions()
    {
        for (Map<String, Object> row : mapper.selectAuctionsToStart())
        {
            mapper.startAuction(longValue(row.get("auctionId")));
        }
        for (Map<String, Object> row : mapper.selectAuctionsToFinish())
        {
            settleAuction(longValue(row.get("auctionId")));
        }
    }

    @Scheduled(fixedDelay = 60000L, initialDelay = 30000L)
    @Transactional(rollbackFor = Exception.class)
    public void advanceOrders()
    {
        for (Map<String, Object> row : mapper.selectOrdersToAutoClose())
        {
            Long orderId = longValue(row.get("orderId"));
            Long userId = longValue(row.get("userId"));
            Map<String, Object> order = mapper.lockOrder(orderId, userId);
            if (order == null || !"pending_payment".equals(order.get("status")))
            {
                continue;
            }
            if (paypalGuard.blocksPayment(orderId)) continue;
            if (mapper.updateOrderStatus(orderId, "pending_payment", "cancelled", "cancelled_at", intValue(order.get("version"))) > 0)
            {
                DepositSettlement.onOrder(mapper, order, "cancelled");
                mapper.cancelOrderSettlement(orderId);
                for (Map<String, Object> item : mapper.selectOrderItems(orderId))
                {
                    ProductSkus.restore(mapper, item);
                }
            }
        }
        for (Map<String, Object> row : mapper.selectOrdersToAutoReceive())
        {
            Long orderId = longValue(row.get("orderId"));
            Long userId = longValue(row.get("userId"));
            Map<String, Object> order = mapper.lockOrder(orderId, userId);
            if (order != null && "shipped".equals(order.get("status")))
            {
                try { paypalGuard.requireFulfillmentAllowed(orderId); }
                catch (com.ruoyi.common.exception.ServiceException pendingPayment) { continue; }
                if (mapper.updateOrderStatus(orderId, "shipped", "received", "received_at", intValue(order.get("version"))) > 0) {
                    DepositSettlement.onOrder(mapper, order, "received");
                    OrderSettlement.receive(mapper, order);
                }
            }
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void settleAuction(Long auctionId)
    {
        Map<String, Object> auction = mapper.lockAuctionById(auctionId);
        if (auction == null || !"running".equals(auction.get("status")))
        {
            return;
        }
        // The scheduler's candidate list may predate a bid that extended this auction.
        if (!AuctionExtension.hasEnded(auction.get("endTime"), new java.util.Date())) return;
        Long winnerId = longValue(auction.get("winnerUserId"));
        List<Map<String, Object>> deposits = mapper.selectAuctionDeposits(auctionId);
        if (winnerId == null)
        {
            if (mapper.finishAuction(auctionId, "failed", intValue(auction.get("version"))) > 0)
            {
                releaseDeposits(deposits, null, auctionId);
                liveSettled(auction);
            }
            return;
        }
        Map<String, Object> goods = mapper.lockGoodsById(longValue(auction.get("goodsId")));
        if (goods == null || intValue(goods.get("stock")) < 1)
        {
            mapper.finishAuction(auctionId, "failed", intValue(auction.get("version")));
            releaseDeposits(deposits, null, auctionId);
            liveSettled(auction);
            log.error("拍卖结算失败，作品库存不足 auctionId={}", auctionId);
            return;
        }
        if (mapper.decreaseGoodsStock(longValue(goods.get("goodsId")), 1, intValue(goods.get("version"))) == 0)
        {
            throw new IllegalStateException("拍卖结算库存并发冲突 " + auctionId);
        }
        if (mapper.finishAuction(auctionId, "success", intValue(auction.get("version"))) == 0)
        {
            throw new IllegalStateException("拍卖状态并发冲突 " + auctionId);
        }
        mapper.markWinnerBid(auctionId, winnerId);
        liveSettled(auction);
        BigDecimal depositAmount = BigDecimal.ZERO;
        Map<String, Object> rules = TradeTerms.read(auction.get("ruleSnapshot"));
        Map<String, Object> winnerAgreement = null;
        for (Map<String, Object> deposit : deposits)
        {
            Long depositUserId = longValue(deposit.get("userId"));
            BigDecimal amount = decimal(deposit.get("amount"));
            if (winnerId.equals(depositUserId))
            {
                winnerAgreement = TradeTerms.read(deposit.get("acceptedRules"));
                if (AuctionTradeRules.offsetsPayment(rules)) depositAmount = amount;
                if (rules.isEmpty() && mapper.updateDepositStatus(longValue(deposit.get("depositId")), "frozen", "deducted") > 0)
                {
                    if (mapper.deductFrozenBalance(winnerId, amount) != 1) throw new IllegalStateException("保证金扣除异常，事务已回滚");
                    depositAmount = amount;
                }
            }
            else if (mapper.updateDepositStatus(longValue(deposit.get("depositId")), "frozen", "released") > 0
                    && !DepositSettlement.refundPaid(mapper, deposit, "未中拍，保证金原路退回"))
            {
                if (mapper.releaseFrozenBalance(depositUserId, amount) != 1) throw new IllegalStateException("保证金退还异常，事务已回滚");
                insertWallet(depositUserId, amount, auctionId, "保证金解冻");
            }
        }
        BigDecimal winningPrice = decimal(auction.get("currentPrice"));
        BigDecimal payAmount = winningPrice.subtract(depositAmount).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        Map<String, Object> address = first(mapper.selectAddresses(winnerId));
        BigDecimal freight = BigDecimal.ZERO;
        if (!rules.isEmpty())
        {
            if (winnerAgreement == null || winnerAgreement.isEmpty()) throw new IllegalStateException("新规则拍卖缺少赢家确认记录 " + auctionId);
            address = TradeTerms.read(winnerAgreement.get("deliveryAddress"));
            freight = TradeTerms.freight(rules.get("goodsTerms"), address, 1);
            if (AuctionTradeRules.offsetsPayment(rules)) depositAmount = depositAmount.min(winningPrice);
            payAmount = winningPrice.add(freight).subtract(depositAmount); // Offset is reserved until full payment; otherwise deposit stays separate.
        }
        Map<String, Object> order = new HashMap<String, Object>();
        order.put("orderNo", businessNo("AUC"));
        order.put("userId", winnerId);
        order.put("merchantId", goods.get("merchantId"));
        order.put("auctionId", auctionId);
        order.put("orderType", "auction");
        order.put("status", "pending_payment");
        order.put("goodsAmount", winningPrice);
        order.put("freightAmount", freight);
        order.put("discountAmount", depositAmount);
        order.put("payAmount", payAmount);
        if (!rules.isEmpty())
        {
            order.put("auctionRules", JSON.toJSONString(rules));
            // Database NOW() also creates created_at and drives expiry; keep both clocks identical.
            order.put("paymentHours", ((Number) rules.get("paymentHours")).intValue());
            order.put("paymentDeadline", java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().plusHours(((Number) rules.get("paymentHours")).longValue())));
        }
        order.put("addressSnapshot", JSON.toJSONString(address == null ? Collections.emptyMap() : address));
        order.put("buyerRemark", "竞拍成交订单，请在支付前确认收货地址");
        mapper.insertOrder(order);
        OrderSettlement.snapshot(mapper, order);
        Map<String, Object> item = new HashMap<String, Object>();
        item.put("orderId", order.get("orderId"));
        item.put("goodsId", goods.get("goodsId"));
        item.put("title", goods.get("title"));
        item.put("image", goods.get("image"));
        item.put("price", winningPrice);
        item.put("quantity", 1);
        item.put("totalAmount", winningPrice);
        item.put("sizeText", goods.get("sizeText"));
        item.put("weightGrams", goods.get("weightGrams"));
        item.put("artCategory", goods.get("artCategory"));
        item.put("version", goods.get("version"));
        item.put("tradeTerms", rules.isEmpty() ? goods.get("tradeTerms") : JSON.toJSONString(rules.get("goodsTerms")));
        item.put("termsConfirmed", rules.isEmpty() ? 0 : 1);
        mapper.insertOrderItem(item);
        if (AuctionTradeRules.offsetsPayment(rules) && payAmount.signum() == 0)
        {
            // A deposit covering the complete order needs no zero-yuan payment from the buyer.
            if (mapper.updateOrderStatus(longValue(order.get("orderId")), "pending_payment", "pending_shipment", "paid_at", 0) != 1)
                throw new IllegalStateException("保证金结清订单状态冲突");
            DepositSettlement.onOrder(mapper, order, "paid");
        }
    }

    /** 直播间只通过版本号得知结算结果；随本事务提交后立即推送给观众。 */
    private void liveSettled(Map<String, Object> auction)
    {
        if (liveAuctionGuard != null) liveAuctionGuard.settled(auction);
    }

    private void releaseDeposits(List<Map<String, Object>> deposits, Long excludedUserId, Long auctionId)
    {
        for (Map<String, Object> deposit : deposits)
        {
            Long userId = longValue(deposit.get("userId"));
            if (excludedUserId != null && excludedUserId.equals(userId))
            {
                continue;
            }
            BigDecimal amount = decimal(deposit.get("amount"));
            if (mapper.updateDepositStatus(longValue(deposit.get("depositId")), "frozen", "released") > 0
                    && !DepositSettlement.refundPaid(mapper, deposit, "拍品流拍，保证金原路退回"))
            {
                if (mapper.releaseFrozenBalance(userId, amount) != 1) throw new IllegalStateException("保证金退还异常，事务已回滚");
                insertWallet(userId, amount, auctionId, "保证金解冻");
            }
        }
    }

    private void insertWallet(Long userId, BigDecimal amount, Long auctionId, String remark)
    {
        Map<String, Object> user = mapper.selectUserById(userId);
        Map<String, Object> tx = new HashMap<String, Object>();
        tx.put("txNo", businessNo("TX"));
        tx.put("userId", userId);
        tx.put("txType", "deposit_release");
        tx.put("direction", "unfreeze");
        tx.put("amount", amount);
        tx.put("balanceAfter", user.get("balance"));
        tx.put("relatedType", "auction");
        tx.put("relatedId", auctionId);
        tx.put("remark", remark);
        mapper.insertWalletTx(tx);
    }

    private static Map<String, Object> first(List<Map<String, Object>> values)
    {
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static Long longValue(Object value)
    {
        return value == null ? null : Long.valueOf(String.valueOf(value));
    }

    private static int intValue(Object value)
    {
        return value == null ? 0 : Integer.parseInt(String.valueOf(value));
    }

    private static BigDecimal decimal(Object value)
    {
        return value == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(value));
    }

    private static String businessNo(String prefix)
    {
        return prefix + System.currentTimeMillis() + (100000 + RANDOM.nextInt(900000));
    }
}
