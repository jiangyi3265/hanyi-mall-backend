package com.ruoyi.auction.service;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.common.exception.ServiceException;
@Component
public class WechatOrderGuard {
 @Autowired LiveStore db;
 public boolean storageReady(){return db.count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('auc_wechat_payment','auc_wechat_refund','auc_wechat_identity','auc_wechat_oauth')")==4;}
 public Map<String,Object> active(Long oid){return storageReady()?db.one("SELECT * FROM auc_wechat_payment WHERE order_id=? AND status IN ('pending','review','completed','refunding') ORDER BY created_at DESC LIMIT 1",oid):null;}
 public void requireNoPendingPayment(Long oid){if(active(oid)!=null)throw new ServiceException("该订单有微信付款，请先查询或关闭原付款，勿重复付款");}
 public void requireFulfillmentAllowed(Long oid){Map<String,Object> p=storageReady()?db.one("SELECT * FROM auc_wechat_payment WHERE order_id=? AND status<>'closed' ORDER BY created_at DESC LIMIT 1",oid):null;if(p!=null&&(!"completed".equals(p.get("status"))||db.count("SELECT COUNT(*) FROM auc_wechat_refund WHERE payment_no=? ",p.get("payment_no"))>0))throw new ServiceException("微信款项正在核查或退款，暂不能结算");}
}
