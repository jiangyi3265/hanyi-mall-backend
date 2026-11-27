package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import com.ruoyi.common.exception.ServiceException;

/** One platform-wide freight for addresses outside China, charged once per order. An empty country means a domestic address. */
public final class OverseasFreight {
    public static final String CONFIG_KEY = "delivery.overseas_freight";
    private static final BigDecimal MAXIMUM = new BigDecimal("99999.99");
    private OverseasFreight() { }

    public static boolean overseas(Map<?,?> address) {
        return address != null && address.get("country") != null && !String.valueOf(address.get("country")).trim().isEmpty();
    }
    public static Map<String,Object> configuration(Object raw) {
        Map<String,Object> input = TradeTerms.read(raw), result = new LinkedHashMap<>();
        if (!(input.get("enabled") instanceof Boolean)) throw new ServiceException("请选择是否开放海外配送");
        BigDecimal fee = TradeTerms.money(input.get("fee"), "海外运费须为有效金额，最多两位小数");
        if (fee.compareTo(MAXIMUM) > 0) throw new ServiceException("海外运费不能超过99999.99元");
        result.put("enabled", input.get("enabled"));
        result.put("fee", fee.setScale(2).toPlainString());
        return result;
    }
    /** The operator's current fee, or null while overseas delivery is closed. */
    public static BigDecimal fee(Object raw) {
        if (raw == null || String.valueOf(raw).trim().isEmpty()) return null;
        Map<String,Object> config = configuration(raw);
        return Boolean.TRUE.equals(config.get("enabled")) ? new BigDecimal(String.valueOf(config.get("fee"))) : null;
    }
    /** The fee stamped on the address when it was quoted, so a deposit snapshot keeps what the buyer agreed to. */
    public static BigDecimal charged(Map<?,?> address) {
        if (address.get("overseasFreight") == null) throw new ServiceException("暂不支持配送到海外地址，请更换国内收货地址");
        return new BigDecimal(String.valueOf(address.get("overseasFreight")));
    }
}
