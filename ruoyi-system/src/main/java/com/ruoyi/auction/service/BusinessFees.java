package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;
import com.ruoyi.common.exception.ServiceException;

/** Rates approved by the operator. New transactions snapshot fees; old records retain their terms. */
public final class BusinessFees {
    public static final String CONFIG_KEY = "business.fees";
    public static final String DEFAULT_CONFIG = "{\"mallCommissionRate\":10,\"auctionCommissionRate\":12,\"withdrawalFeeRate\":3}";
    private BusinessFees() { }

    public static Map<String,Object> configuration(Object raw) {
        Map<String,Object> input = TradeTerms.read(raw), result = new LinkedHashMap<>();
        for (String key : new String[]{"mallCommissionRate","auctionCommissionRate","withdrawalFeeRate"})
            result.put(key, rate(input.get(key)));
        return result;
    }
    public static BigDecimal rate(Object raw) {
        String value = raw == null ? "" : String.valueOf(raw).trim();
        if (!value.matches("\\d{1,2}(\\.\\d{1,2})?")) throw new ServiceException("费率须为1%至20%，最多两位小数，请检查后台佣金与提现费率配置");
        BigDecimal rate = new BigDecimal(value);
        if (rate.compareTo(BigDecimal.ONE)<0 || rate.compareTo(new BigDecimal("20"))>0)
            throw new ServiceException("费率须在1%至20%之间");
        return rate.setScale(2);
    }
    /** A blank item override inherits the supplier's shop setting. Zero is an explicit rate. */
    public static BigDecimal distributionRate(Object raw) {
        String value = raw == null ? "" : raw.toString().trim();
        if (value.isEmpty()) return null;
        if (!value.matches("\\d{1,3}(\\.\\d{1,2})?") || new BigDecimal(value).compareTo(new BigDecimal("100")) > 0)
            throw new ServiceException("分销佣金比例须为0至100，最多两位小数");
        return new BigDecimal(value);
    }

    public static BigDecimal distributionEstimate(BigDecimal price, BigDecimal platformRate, BigDecimal hostRate) {
        BigDecimal fee = price.multiply(platformRate).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
        return price.subtract(fee).multiply(hostRate).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
    }

    public static String percent(Object rate) { return new BigDecimal(String.valueOf(rate)).stripTrailingZeros().toPlainString(); }
    public static String sellerNotice(String type, Object rate) {
        return ("auction".equals(type) ? "拍卖" : "商城") + "当前卖家佣金" + percent(rate)
            + "%：从成交商品货款扣除，运费不计佣金，买家无需另付佣金。以订单生成时的费率为准，收货后按订单结算记录入账。";
    }

    public static BigDecimal amount(Object value) {
        String text = value == null ? "" : String.valueOf(value).trim();
        if (!text.matches("\\d{1,12}(\\.\\d{1,2})?")) throw new ServiceException("提现金额须为有效金额，最多两位小数");
        BigDecimal amount = new BigDecimal(text).setScale(2);
        if (amount.compareTo(BigDecimal.ONE) < 0) throw new ServiceException("提现金额不能低于1元");
        return amount;
    }

    public static Map<String,Object> withdrawal(Object value, Object configuredRate) {
        BigDecimal amount = amount(value);
        BigDecimal rate = rate(configuredRate);
        BigDecimal fee = amount.multiply(rate).divide(new BigDecimal("100"),2,RoundingMode.HALF_UP);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("amount",amount); result.put("feeRate",rate);
        result.put("feeAmount",fee); result.put("netAmount",amount.subtract(fee));
        return result;
    }

    public static void confirmWithdrawal(Map<String,Object> body, Map<String,Object> quote) {
        for (String field : new String[]{"feeRate","feeAmount","netAmount"}) {
            Object raw=body.get(field);
            if (raw == null || !String.valueOf(raw).matches("\\d{1,12}(\\.\\d{1,2})?")
                || new BigDecimal(String.valueOf(raw)).compareTo((BigDecimal)quote.get(field)) != 0)
                throw new ServiceException("提现费用已更新，请刷新页面核对"+percent(quote.get("feeRate"))+"%手续费和实际到账金额后重新提交");
        }
    }
}
