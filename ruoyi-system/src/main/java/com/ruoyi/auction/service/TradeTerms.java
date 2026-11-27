package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;

/** Versioned merchandise terms. Old records stay unspecified, never retroactively labelled free/no-return. */
public final class TradeTerms
{
    public static final List<String> PROVINCES = Arrays.asList("北京市", "天津市", "河北省", "山西省", "内蒙古自治区", "辽宁省", "吉林省", "黑龙江省", "上海市", "江苏省", "浙江省", "安徽省", "福建省", "江西省", "山东省", "河南省", "湖北省", "湖南省", "广东省", "广西壮族自治区", "海南省", "重庆市", "四川省", "贵州省", "云南省", "西藏自治区", "陕西省", "甘肃省", "青海省", "宁夏回族自治区", "新疆维吾尔自治区", "台湾省", "香港特别行政区", "澳门特别行政区");
    private TradeTerms() { }
    @SuppressWarnings("unchecked")
    public static Map<String, Object> read(Object value)
    {
        if (value == null || "".equals(value)) return new LinkedHashMap<>();
        if (value instanceof Map) return new LinkedHashMap<>((Map<String, Object>) value);
        try { return new LinkedHashMap<>(JSON.parseObject(String.valueOf(value))); }
        catch (RuntimeException e) { throw new ServiceException("交易规则格式不正确，请重新填写"); }
    }
    public static String normalize(Object value)
    {
        Map<String, Object> source = read(value), result = new LinkedHashMap<>();
        String returns = text(source.get("returnPolicy")), shipping = text(source.get("shippingPolicy"));
        if (!Arrays.asList("seven_days", "excluded").contains(returns)) throw new ServiceException("请选择退换货规则");
        String reason = text(source.get("returnReason"));
        if ("excluded".equals(returns) && (reason.length() < 4 || reason.length() > 300))
            throw new ServiceException("请说明依法不适用七天无理由退货的依据（4至300字），不能排除质量问题等法定售后责任");
        if (!Arrays.asList("free", "paid", "remote").contains(shipping)) throw new ServiceException("请选择配送规则");
        List<String> provinces = new ArrayList<>();
        BigDecimal fee = BigDecimal.ZERO;
        if (!"free".equals(shipping))
        {
            fee = money(source.get("fee"), "请填写每件运费，最多两位小数");
            if (fee.signum() <= 0) throw new ServiceException("不包邮时每件运费必须大于0元");
        }
        if ("remote".equals(shipping))
        {
            Object areas = source.get("remoteProvinces");
            if (!(areas instanceof List) || ((List<?>) areas).isEmpty()) throw new ServiceException("请选择不包邮的省级地区");
            for (Object area : (List<?>) areas)
            {
                String name = text(area);
                if (!PROVINCES.contains(name)) throw new ServiceException("不包邮地区无效，请重新选择");
                if (!provinces.contains(name)) provinces.add(name);
            }
        }
        result.put("version", 1); result.put("returnPolicy", returns);
        result.put("returnReason", "excluded".equals(returns) ? reason : "");
        result.put("shippingPolicy", shipping); result.put("fee", fee.toPlainString());
        result.put("remoteProvinces", provinces);
        return JSON.toJSONString(result);
    }
    public static BigDecimal money(Object value, String message)
    {
        String raw = text(value);
        if (!raw.matches("\\d{1,8}(\\.\\d{1,2})?")) throw new ServiceException(message);
        return new BigDecimal(raw);
    }
    public static BigDecimal freight(Object terms, Map<String, Object> address, int quantity)
    {
        if (OverseasFreight.overseas(address)) return OverseasFreight.charged(address);
        Map<String, Object> t = read(terms);
        if (t.isEmpty() || "free".equals(t.get("shippingPolicy"))) return BigDecimal.ZERO;
        if ("remote".equals(t.get("shippingPolicy")))
        {
            if (address == null || text(address.get("province")).isEmpty()) throw new ServiceException("请先补全收货省份，以计算运费");
            if (!PROVINCES.contains(text(address.get("province")))) throw new ServiceException("收货省份格式需更新，请重新选择省市区");
            if (!((List<?>) t.get("remoteProvinces")).contains(address.get("province"))) return BigDecimal.ZERO;
        }
        return money(t.get("fee"), "运费规则异常").multiply(BigDecimal.valueOf(quantity));
    }
    public static List<String> describe(Object terms)
    {
        Map<String, Object> t = read(terms);
        if (t.isEmpty()) return Arrays.asList("售后与配送：历史商品未设置，请联系商家确认");
        String returns = "excluded".equals(t.get("returnPolicy")) ? "不适用七天无理由退货：" + t.get("returnReason") : "支持七天无理由退换（商品完好）";
        String shipping = "free".equals(t.get("shippingPolicy")) ? "包邮" : "paid".equals(t.get("shippingPolicy")) ? "不包邮，每件运费￥" + t.get("fee")
                : "偏远地区不包邮（" + String.join("、", (List<String>) t.get("remoteProvinces")) + "），以上地区每件运费￥" + t.get("fee") + "，其他地区包邮";
        return Arrays.asList(returns, "质量问题、描述不符等法定售后责任不受上述选项限制。", shipping);
    }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
}
