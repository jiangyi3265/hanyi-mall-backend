package com.ruoyi.auction.service;

import java.util.Arrays;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.ruoyi.auction.mapper.PayPalMapper;
import com.ruoyi.common.exception.ServiceException;

/** Called while the business order is locked; installing disabled code needs no migration. */
@Component
public class PayPalOrderGuard {
    @Autowired private PayPalMapper mapper;
    @Autowired(required=false) private WechatOrderGuard wechat;
    @Autowired(required=false) private AlipayOrderGuard alipay;
    @Autowired(required=false) private ShouqianbaOrderGuard sqb;
    public boolean storageReady() { return mapper.storageTables() == 2; }
    public Map<String,Object> active(Long orderId) {
        if (!storageReady()) return null;
        Map<String,Object> risk=mapper.risk(orderId);
        return risk==null?mapper.active(orderId):risk;
    }
    public boolean blocksPayment(Long orderId) { return (wechat!=null && wechat.active(orderId)!=null) || active(orderId) != null || (alipay!=null && alipay.blocksPayment(orderId)) || (sqb!=null && sqb.blocksPayment(orderId)); }
    public void requireNoPayPalPayment(Long orderId) {
        if(wechat!=null) wechat.requireNoPendingPayment(orderId);
        if(sqb!=null) sqb.requireNoPendingPayment(orderId);
        if (active(orderId)!=null) throw new ServiceException("该订单有PayPal支付待确认，请先查询支付结果，勿重复付款或取消");
    }
    public void requireNoAlipayPayment(Long orderId) { if(wechat!=null) wechat.requireNoPendingPayment(orderId); if(alipay!=null) alipay.requireNoPendingPayment(orderId); if(sqb!=null) sqb.requireNoPendingPayment(orderId); }
    public void requireNoPendingPayment(Long orderId) {
        requireNoPayPalPayment(orderId);
        requireNoAlipayPayment(orderId);
    }
    public void requireFulfillmentAllowed(Long orderId) {
        if(wechat!=null) wechat.requireFulfillmentAllowed(orderId);
        if(sqb!=null) sqb.requireFulfillmentAllowed(orderId);
        if(alipay!=null) alipay.requireFulfillmentAllowed(orderId);
        Map<String,Object> payment = active(orderId);
        if (payment != null && (!Arrays.asList("completed").contains(payment.get("status")) || mapper.riskEvent(payment)!=null))
            throw new ServiceException("PayPal付款正在核查或退款，暂不能发货或结算");
    }
}
