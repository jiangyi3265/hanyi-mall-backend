package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** All calls execute inside the caller's order transaction. No backfill of legacy orders. */
public final class OrderSettlement {
    private OrderSettlement() { }
    public static void snapshot(AuctionMapper mapper, Map<String,Object> order) {
        boolean merchandise = Arrays.asList("normal","auction").contains(order.get("orderType"));
        if (merchandise && !"approved".equals(mapper.lockTradingMerchant(id(order.get("merchantId")))))
            throw new ServiceException("店铺已停止交易");
        Map<String,Object> fees = BusinessFees.configuration(mapper.selectBusinessFeesConfig());
        if (mapper.insertOrderSettlement(id(order.get("orderId")), (BigDecimal)fees.get("auctionCommissionRate"), (BigDecimal)fees.get("mallCommissionRate")) != 1)
            throw new ServiceException("商家结算资料或佣金率异常，订单未创建，请联系平台");
        if (merchandise) {
            Long oid=id(order.get("orderId"));
            if(mapper.snapshotShopOrder(oid)!=1) throw new ServiceException("店铺收入快照创建失败");
            if("auction".equals(order.get("orderType"))) mapper.assignShopHost(oid,null);
        }
    }
    public static void receive(AuctionMapper mapper, Map<String,Object> order) {
        receive(mapper,order,null);
    }
    /** Validated net income may be credited to a segregated service-income account. */
    public static void receive(AuctionMapper mapper, Map<String,Object> order, java.util.function.Consumer<Map<String,Object>> credit) {
        Long orderId=id(order.get("orderId"));
        Map<String,Object> s=mapper.lockOrderSettlement(orderId);
        if (s == null) return; // Legacy: needs reconciliation and explicit approval, never auto-credit.
        if ("settled".equals(s.get("status"))) return;
        if (!"pending".equals(s.get("status"))) throw new ServiceException("结算状态异常，未入账");
        Map<String,Object> payment=mapper.selectSettlementPayment(orderId);
        if (payment==null || !Arrays.asList("received","completed").contains(payment.get("status")) || payment.get("paidAt")==null)
            throw new ServiceException("订单未付款收货，不能结算");
        BigDecimal gross=money(s.get("grossAmount")), base=money(s.get("commissionBase")), rate=money(s.get("commissionRate")), fee=money(s.get("commissionAmount")), net=money(s.get("netAmount"));
        BigDecimal paid=money(payment.get("cashPaid")).add(money(payment.get("depositPaid")));
        if (gross.signum()<0 || base.signum()<0 || fee.signum()<0 || money(s.get("freightAmount")).signum()<0
            || rate.signum()<0 || rate.compareTo(new BigDecimal("100"))>0 || net.signum()<0
            || gross.compareTo(paid)!=0 || money(payment.get("cashPaid")).compareTo(money(payment.get("payAmount")))!=0
            || base.add(money(s.get("freightAmount"))).compareTo(gross)!=0
            || base.multiply(rate).divide(new BigDecimal("100"),2,RoundingMode.HALF_UP).compareTo(fee)!=0
            || net.add(fee).compareTo(gross)!=0)
            throw new ServiceException("订单实收与结算金额不一致，未入账，请联系平台核对");
        Long seller=id(s.get("sellerUserId"));
        if(credit!=null) {
            if(mapper.completeOrderSettlement(orderId)!=1) throw new ServiceException("结算状态已变化，请刷新");
            credit.accept(s);
            return;
        }
        Map<String,Object> split=mapper.shopOrderSplit(orderId);
        if(split!=null) {
            BigDecimal host=money(split.get("hostAmount"));
            if(host.signum()<0 || host.compareTo(base.subtract(fee))>0) throw new ServiceException("主播提成金额异常");
            if(mapper.completeOrderSettlement(orderId)!=1) throw new ServiceException("订单结算状态已变化");
            mapper.creditShop(id(split.get("merchantId")),net.subtract(host));
            if(host.signum()>0) {
                Long uid=id(split.get("hostId"));
                mapper.creditShopHost(uid,host);
                if(mapper.recordShopHostIncome(orderId,uid,host)!=1)throw new ServiceException("主播提成入账失败");
            }
            return;
        }
        Map<String,Object> user=mapper.lockUserBalanceById(seller);
        if(user==null) throw new ServiceException("收款商家账户不存在");
        BigDecimal before=money(user.get("balance")), after=before.add(net);
        if(after.compareTo(new BigDecimal("999999999999.99"))>0) throw new ServiceException("商家余额超出可记录范围，未入账");
        if(mapper.completeOrderSettlement(orderId)!=1) throw new ServiceException("结算状态已变化，请刷新");
        if(net.signum()>0 && mapper.adjustUserBalance(seller,before,after,((Number)user.get("version")).intValue())!=1)
            throw new ServiceException("商家余额更新失败，结算已回滚");
        Map<String,Object> tx=new HashMap<>();
        tx.put("txNo","SETTLE_"+orderId); // Unique wallet key provides a second duplicate-write barrier.
        tx.put("userId",seller); tx.put("txType","merchant_settlement"); tx.put("direction","income");
        tx.put("amount",net); tx.put("balanceAfter",after); tx.put("relatedType","order"); tx.put("relatedId",orderId);
        tx.put("remark","订单 "+s.get("orderNo")+" 收货结算：实收"+gross+"，佣金"+fee+"，净入账"+net);
        if(mapper.insertWalletTx(tx)!=1) throw new ServiceException("结算流水写入失败，已回滚");
    }
    private static Long id(Object v) { return Long.valueOf(String.valueOf(v)); }
    private static BigDecimal money(Object v) {
        if(v==null) throw new ServiceException("结算金额缺失");
        return new BigDecimal(String.valueOf(v));
    }
}
