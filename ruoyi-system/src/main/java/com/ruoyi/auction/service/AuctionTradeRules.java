package com.ruoyi.auction.service;

import java.math.*;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;

/** Monetary policy has no implicit defaults. It is frozen per auction before accepting money. */
public final class AuctionTradeRules
{
    public static final String CONFIG_KEY = "auction.trade_rules";
    private AuctionTradeRules() { }
    public static void ensureGoodsEditable(com.ruoyi.auction.mapper.AuctionMapper mapper, Long goodsId)
    {
        // Serialize with auction creation, then use a current read (not an older transaction snapshot).
        mapper.lockGoodsById(goodsId);
        if (mapper.lockActiveAuctionForGoods(goodsId) != null)
            throw new ServiceException("作品已有未结束的拍卖，须先取消场次再修改或下架；取消将全额退还参拍保证金");
    }
    public static Map<String, Object> configuration(Object raw)
    {
        Map<String, Object> c = TradeTerms.read(raw);
        if (!Boolean.TRUE.equals(c.get("enabled"))) throw new ServiceException("平台尚未启用保证金新规则，请联系运营完成配置");
        if (!Arrays.asList("start_price", "goods_price").contains(c.get("base"))) throw new ServiceException("请配置保证金计算基准");
        if (!Arrays.asList("paid", "received", "offset").contains(c.get("refundAt"))) throw new ServiceException("请配置中拍保证金处理方式");
        String hours = String.valueOf(c.get("paymentHours"));
        if (!hours.matches("\\d{1,3}") || Integer.parseInt(hours) < 1 || Integer.parseInt(hours) > 720) throw new ServiceException("付款期限须配置为1至720小时");
        BigDecimal penalty = TradeTerms.money(c.get("penaltyPercent"), "请配置违约扣罚比例（0至100）");
        if (penalty.compareTo(new BigDecimal("100")) > 0) throw new ServiceException("扣罚比例不能超过100%");
        return c;
    }
    public static Map<String, Object> create(Object raw, Object ratioValue, BigDecimal startPrice, Map<String, Object> goods)
    {
        Map<String, Object> c = configuration(raw);
        BigDecimal ratio = TradeTerms.money(ratioValue, "保证金比例须为5%至20%，最多两位小数");
        if (ratio.compareTo(new BigDecimal("5")) < 0 || ratio.compareTo(new BigDecimal("20")) > 0) throw new ServiceException("保证金比例须在5%至20%之间");
        BigDecimal baseAmount = "start_price".equals(c.get("base")) ? startPrice : new BigDecimal(String.valueOf(goods.get("price")));
        BigDecimal deposit = baseAmount.multiply(ratio).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
        if (baseAmount.signum() <= 0 || deposit.signum() <= 0) throw new ServiceException("计算出的保证金不足0.01元，请调整价格或比例");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("version", offsetsPayment(c) ? 2 : 1); r.put("base", c.get("base")); r.put("baseAmount", baseAmount.toPlainString());
        if (offsetsPayment(c)) { r.put("refundWithinHours", 24); r.put("fundingChannel", "balance"); }
        r.put("ratio", ratio.toPlainString()); r.put("depositAmount", deposit.toPlainString());
        r.put("refundAt", c.get("refundAt")); r.put("paymentHours", Integer.parseInt(String.valueOf(c.get("paymentHours"))));
        r.put("penaltyPercent", String.valueOf(c.get("penaltyPercent"))); r.put("penaltyMode", "manual_review");
        r.put("goodsTerms", TradeTerms.read(TradeTerms.normalize(goods.get("tradeTerms"))));
        r.put("extensionWindowMinutes", 5); r.put("extensionMaximumMinutes", 30);
        return r;
    }
    /** Creation accepts a ratio only. Stale clients must not silently submit an arbitrary amount. */
    public static Map<String, Object> createFromRequest(Object raw, Map<String, Object> body, BigDecimal startPrice, Map<String, Object> goods)
    {
        if (body.get("depositRatio") == null || String.valueOf(body.get("depositRatio")).trim().isEmpty())
            throw new ServiceException("请刷新发布页面，填写5%～20%的保证金比例，不能直接填写保证金金额");
        Map<String, Object> rules = create(raw, body.get("depositRatio"), startPrice, goods);
        if (body.containsKey("depositAmount"))
        {
            BigDecimal supplied = TradeTerms.money(body.get("depositAmount"), "保证金金额无效，请刷新后按5%～20%填写比例");
            BigDecimal expected = new BigDecimal(String.valueOf(rules.get("depositAmount")));
            if (supplied.compareTo(expected) != 0)
                throw new ServiceException("保证金不能自行填写金额，须按5%～20%的比例计算，本次应为" + expected.toPlainString() + "元");
        }
        return rules;
    }
    public static List<String> describe(Object raw)
    {
        List<String> lines = new ArrayList<>(describePayment(raw));
        lines.add(0, "live".equals(TradeTerms.read(raw).get("channel")) ? "直播竞拍最后10秒内每次有效出价，倒计时重置为10秒。" : AuctionExtension.RULE);
        return lines;
    }
    private static List<String> describePayment(Object raw)
    {
        Map<String, Object> r = TradeTerms.read(raw);
        if (r.isEmpty()) return Arrays.asList("历史拍卖沿用原保证金规则，成交后抵扣货款。");
        if ("live".equals(r.get("channel"))) return Arrays.asList(
                "本场固定保证金￥" + r.get("depositAmount") + "，通过微信、支付宝或 PayPal 缴纳，也可用账户余额；未中拍或流拍自动原路退回。",
                "中拍保证金抵扣货款，成交后48小时内补足尾款和运费；超出货款部分在结清时退回。",
                "中拍后主动取消或48小时内未付清，订单关闭并按参拍时确认的规则扣除全部保证金，拍品重新列入预告；争议可联系客服申诉。");
        if (offsetsPayment(r)) return Arrays.asList("本专场《竞买须知》",
                "保证金：按" + ("start_price".equals(r.get("base")) ? "起拍价" : "商品售价") + "￥" + r.get("baseAmount") + "的" + r.get("ratio") + "%计算，金额￥" + r.get("depositAmount") + "（四舍五入至分）。",
                "付款期限：竞拍成功后" + r.get("paymentHours") + "小时内完成全额付款，逾期系统自动关闭订单。保证金自动计入货款，买家仅补足尾款和运费；未补足前保证金由平台保留。",
                "保证金退回：未中标者在拍卖结束后24小时内自动原路退回。通过微信、支付宝或 PayPal 缴纳，也可用账户余额，按原付款方式退回；中标保证金抵扣货款，超出货款部分在结清时退回。",
                "违约扣罚：逾期未付款或恶意违约，经平台核实后扣罚保证金的" + r.get("penaltyPercent") + "%，余款退回，并可能限制后续参拍权限。超时仅转待核验，不直接扣罚；争议可联系客服申诉。",
                "具体扣罚比例及付款时长以参拍时确认的本专场《竞买须知》为准，后续配置变更不追溯本场。");
        return Arrays.asList("保证金：按" + ("start_price".equals(r.get("base")) ? "起拍价" : "商品售价") + "￥" + r.get("baseAmount") + "的" + r.get("ratio") + "%计算，金额￥" + r.get("depositAmount") + "（四舍五入至分）。",
                "保证金不能抵扣货款；未拍中在拍卖结束后自动按原付款方式退回。",
                "拍中须在成交后" + r.get("paymentHours") + "小时内支付全部订单款；" + ("paid".equals(r.get("refundAt")) ? "全额支付成功后" : "全额支付并确认收货后（含平台按订单规则自动确认收货）") + "退还保证金至账户可用余额。",
                "逾期未付款或主动取消，保证金转入违约待核验；经平台审核确认违约后，按保证金的" + r.get("penaltyPercent") + "%扣罚，余款退还。存在争议可联系客服申诉，不能把超时直接视为恶意拒付。");
    }
    public static boolean offsetsPayment(Object raw)
    {
        return "offset".equals(TradeTerms.read(raw).get("refundAt"));
    }
}
