package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.service.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

@Service
public class LiveAuctionService {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired AuctionMapper orders;
    @Autowired LiveProxyBids liveProxyBids;
    @Transactional(rollbackFor=Exception.class)
    public void attach(long rid,Map<String,Object> body,String operator) {
        live.available();long aid=id(body.get("auctionId"));Map<String,Object> a=orders.lockAuctionById(aid);Map<String,Object> r=live.room(rid,true);
        require(!"appraisal".equals(r.get("mode")),"固定鉴宝岗位不能关联竞拍拍品");
        require(a!=null&&"preview".equals(a.get("status")),"请选择未开拍的拍品");
        require(db.count("SELECT COUNT(*) FROM auc_goods WHERE goods_id=? AND stock=1 AND has_skus=0 AND storefront_hidden=0 AND audit_status='approved' AND status='on_sale'",a.get("goodsId"))==1,"直播竞拍须为已审核上架、单件库存的拍品");
        require(!Arrays.asList("ended","cancelled").contains(r.get("status")),"已结束或归档直播间不能增加拍品");
        require(db.count("SELECT COUNT(*) FROM auc_deposit WHERE auction_id=?",aid)==0,"已有保证金的场次不能修改竞拍规则");
        require(db.count("SELECT COUNT(*) FROM auc_bid WHERE auction_id=?",aid)==0,"已有出价的场次不能转入直播竞拍");
        require(db.count("SELECT COUNT(*) FROM live_lot WHERE auction_id=?",aid)==0,"该拍品已关联直播间");
        BigDecimal deposit=money(body.get("depositAmount")),increment=money(body.get("bidIncrement"));
        // A deposit that exceeds the sale could not be fully applied, and payment channels refund in full only.
        require(deposit.compareTo(new BigDecimal(db.one("SELECT start_price FROM auc_auction WHERE auction_id=?",aid).get("start_price").toString()))<=0,"保证金不能高于起拍价");
        Map<String,Object> rules=TradeTerms.read(a.get("ruleSnapshot"));require(!rules.isEmpty(),"请先在竞拍管理中配置配送和参拍规则");
        // Balance due within 48 hours by default; operators may set 1-720 hours per lot, the platform rule range.
        rules.put("channel","live");rules.put("refundAt","offset");rules.put("paymentHours",integer(body.getOrDefault("paymentHours",48),1,720));rules.put("penaltyPercent","100");rules.put("penaltyMode","automatic");
        rules.put("depositAmount",deposit.toPlainString());rules.put("fixedDeposit",true);rules.put("fundingChannel","checkout");rules.put("extensionSeconds",10);rules.remove("extensionWindowMinutes");rules.remove("extensionMaximumMinutes");
        db.update("UPDATE auc_auction SET rule_snapshot=?,deposit_amount=?,bid_increment=?,version=version+1 WHERE auction_id=?",JSON.toJSONString(rules),deposit,increment,aid);
        db.update("INSERT INTO live_lot(auction_id,room_id,sort_order) VALUES(?,?,?)",aid,rid,integer(body.getOrDefault("sortOrder",0),0,9999));
        db.update("UPDATE auc_auction SET end_time=DATE_ADD(NOW(),INTERVAL 365 DAY) WHERE auction_id=?",aid);
        live.audit(rid,operator,"attach_lot",aid,rules,"");live.event(rid,"state",map("changed",true),null);
        LiveShowcase.notifyRoom(db,rid,"catalogue_changed","attached:"+aid);
    }
    @Transactional(rollbackFor=Exception.class)
    public void control(long rid,long aid,String token,boolean admin,String operator,Map<String,Object> b) {
        // Auction lock precedes room lock, matching the legacy bid endpoint's guard.
        Map<String,Object> a=orders.lockAuctionById(aid);Map<String,Object> r=live.room(rid,true);live.host(r,admin?null:live.user(token),admin);
        require(a!=null&&db.count("SELECT COUNT(*) FROM live_lot WHERE auction_id=? AND room_id=?",aid,rid)==1,"拍品不属于本场");
        if(!admin)operator="user:"+live.user(token);live.active(r,"auction");String action=text(b.get("action"),24,true),status=String.valueOf(a.get("status"));
        if("start".equals(action)) {
            require("preview".equals(status),"仅未开拍拍品可开始");
            require(db.count("SELECT COUNT(*) FROM auc_auction a JOIN live_lot l ON a.auction_id=l.auction_id WHERE l.room_id=? AND a.status IN ('running','paused')",rid)==0,"请先结束当前拍品");
            Map<String,Object> details=db.one("SELECT duration_seconds FROM live_lot_detail WHERE auction_id=?",aid);
            int seconds=integer(b.getOrDefault("seconds",details==null?120:details.get("duration_seconds")),10,86400);
            db.update("UPDATE auc_auction SET status='running',start_time=NOW(),end_time=DATE_ADD(NOW(),INTERVAL ? SECOND),original_end_time=DATE_ADD(NOW(),INTERVAL ? SECOND),version=version+1 WHERE auction_id=?",seconds,seconds,aid);
            db.update("UPDATE live_room SET active_auction_id=? WHERE id=?",aid,rid);
            LiveCatalogue.notifyLot(db,rid,aid,"started","started");
        } else if("pause".equals(action)) {
            require("running".equals(status)&&!AuctionExtension.hasEnded(a.get("endTime"),new Date(db.now())),"当前拍品已结束或不可暂停");
            db.update("UPDATE live_lot SET paused_seconds=(SELECT GREATEST(1,TIMESTAMPDIFF(SECOND,NOW(),end_time)) FROM auc_auction WHERE auction_id=?) WHERE auction_id=?",aid,aid);
            db.update("UPDATE auc_auction SET status='paused',version=version+1 WHERE auction_id=?",aid);
        } else if("resume".equals(action)) {
            require("paused".equals(status),"当前拍品未暂停");db.update("UPDATE auc_auction a JOIN live_lot l ON l.auction_id=a.auction_id SET a.status='running',a.end_time=DATE_ADD(NOW(),INTERVAL l.paused_seconds SECOND),a.version=a.version+1 WHERE a.auction_id=?",aid);
        } else if("hammer".equals(action)) {
            require(Arrays.asList("running","paused").contains(status),"当前拍品不可落槌");db.update("UPDATE auc_auction SET status='running',end_time=NOW(),version=version+1 WHERE auction_id=?",aid);
        } else if("fail".equals(action)) {
            require(Arrays.asList("preview","running","paused").contains(status),"当前拍品不可流拍");
            db.update("UPDATE auc_auction SET status='failed',version=version+1 WHERE auction_id=?",aid);DepositSettlement.cancelAuction(orders,aid);
            LiveCatalogue.notifyLot(db,rid,aid,"unsold","unsold");
        } else if("increment".equals(action)) {
            require(Arrays.asList("preview","paused").contains(status),"请暂停竞拍后修改加价幅度");
            db.update("UPDATE auc_auction SET bid_increment=?,version=version+1 WHERE auction_id=?",money(b.get("amount")),aid);
        } else throw new com.ruoyi.common.exception.ServiceException("不支持的拍品操作");
        if (liveProxyBids != null) {
            if ("start".equals(action) || "resume".equals(action)) liveProxyBids.schedule(aid);
            else if (Arrays.asList("pause", "hammer", "fail").contains(action)) liveProxyBids.cancelPending(aid);
        }
        live.audit(rid,operator,action,aid,Collections.emptyMap(),"");live.event(rid,"state",map("changed",true),null);
    }
}
