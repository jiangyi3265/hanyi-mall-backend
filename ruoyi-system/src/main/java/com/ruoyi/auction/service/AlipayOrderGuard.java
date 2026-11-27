package com.ruoyi.auction.service;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.ruoyi.auction.mapper.AlipayMapper;
import com.ruoyi.common.exception.ServiceException;

@Component
public class AlipayOrderGuard {
    @Autowired private AlipayMapper mapper;
    public boolean storageReady() { return mapper.storageTables()==1; }
    public Map<String,Object> active(Long orderId) {
        if (!storageReady()) return null;
        Map<String,Object> risk=mapper.risk(orderId);
        return risk==null?mapper.active(orderId):risk;
    }
    public boolean blocksPayment(Long orderId) { return active(orderId)!=null; }
    public void requireNoPendingPayment(Long orderId) {
        if (blocksPayment(orderId)) throw new ServiceException("该订单已有支付宝付款，请先核对或关闭付款，勿重复付款或取消订单");
    }
    public void requireFulfillmentAllowed(Long orderId) {
        Map<String,Object> p=active(orderId);
        if (p!=null && !"completed".equals(p.get("status"))) throw new ServiceException("支付宝款项正在核查，暂不能发货或结算");
    }
}
