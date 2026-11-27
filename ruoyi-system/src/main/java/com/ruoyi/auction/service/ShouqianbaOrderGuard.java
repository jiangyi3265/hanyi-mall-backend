package com.ruoyi.auction.service;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.ruoyi.auction.mapper.ShouqianbaMapper;
import com.ruoyi.common.exception.ServiceException;
@Component
public class ShouqianbaOrderGuard {
    @Autowired private ShouqianbaMapper mapper;
    public boolean storageReady(){return mapper.storageTables()==1;}
    public Map<String,Object> active(Long orderId){if(!storageReady())return null;Map<String,Object> risk=mapper.risk(orderId);return risk==null?mapper.active(orderId):risk;}
    public boolean blocksPayment(Long orderId){return active(orderId)!=null;}
    public void requireNoPendingPayment(Long orderId){if(blocksPayment(orderId))throw new ServiceException("该订单已有收钱吧付款，请先核对付款结果，勿重复付款或取消");}
    public void requireFulfillmentAllowed(Long orderId){Map<String,Object> p=active(orderId);if(p!=null&&!"completed".equals(p.get("status")))throw new ServiceException("收钱吧款项正在核查，暂不能发货或结算");}
}
