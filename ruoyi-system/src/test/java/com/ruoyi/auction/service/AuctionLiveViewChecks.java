package com.ruoyi.auction.service;

import java.lang.reflect.Proxy;
import java.util.*;
import com.ruoyi.auction.mapper.AuctionMapper;
import static com.ruoyi.auction.service.TradeTermsChecks.*;

/** Real view decoration with a strict read-only mapper fixture; race tests use local MySQL/API separately. */
public final class AuctionLiveViewChecks {
    public static void main(String[] args) throws Exception {
        Map<String,Object> row=map("auctionId",1L,"status","running","startTime",new Date(System.currentTimeMillis()-60000),"endTime",new Date(System.currentTimeMillis()+60000),"sellerUserId",99L);
        boolean[] paid={false};
        AuctionMapper mapper=(AuctionMapper)Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),new Class[]{AuctionMapper.class},(p,m,a)->{
            switch(m.getName()) {
                case "selectAuctionById": return new HashMap<>(row);
                case "selectAuctionBids": return Collections.emptyList();
                case "selectUserByToken": return map("userId",10L,"status",1);
                case "selectDeposit": return paid[0]?map("status","frozen"):null;
                default: throw new AssertionError("Unexpected mapper write/read: "+m.getName());
            }
        });
        AuctionAppService app=service(AuctionAppService.class,mapper);
        Map<String,Object> view=app.auctionForViewer(1L,"buyer");
        equal(((Map<?,?>)view.get("bidding")).get("canBid"),false);
        if(!String.valueOf(((Map<?,?>)view.get("bidding")).get("hint")).contains("保证金未缴纳"))throw new AssertionError(view);
        if(view.containsKey("sellerUserId"))throw new AssertionError("Leaked internal seller identifier");
        paid[0]=true;equal(canBid(app),true);
        row.put("winnerUserId",10L);equal(canBid(app),false);
        row.put("winnerUserId",11L);equal(canBid(app),true);
        row.put("sellerUserId",10L);equal(canBid(app),false);row.put("sellerUserId",99L);
        row.put("recentBidCount",3);row.put("recentBidderCount",1);equal(activity(app),"running");
        row.put("recentBidderCount",2);equal(activity(app),"competitive");
        row.put("recentBidCount",2);equal(activity(app),"running");
        row.put("status","preview");equal(canBid(app),false);equal(activity(app),"preview");
        row.put("status","running");row.put("startTime",new Date(System.currentTimeMillis()+60000));equal(canBid(app),false);equal(activity(app),"preview");
        row.put("startTime",new Date(0));row.put("endTime",new Date(1));equal(canBid(app),false);equal(activity(app),"settling");
        for(String status:Arrays.asList("success","failed","cancelled")){row.put("status",status);equal(canBid(app),false);equal(activity(app),status);}
        equal(((Map<?,?>)app.auction(1L).get("bidding")).get("canBid"),false);
        System.out.println("PASS: deposit/leader/owner/anonymous gating, true multi-buyer activity threshold, upcoming/end transition/success/failed/cancelled states and internal identifier removal");
    }
    static Object canBid(AuctionAppService app){return ((Map<?,?>)app.auctionForViewer(1L,"buyer").get("bidding")).get("canBid");}
    static Object activity(AuctionAppService app){return app.auctionForViewer(1L,"buyer").get("activity");}
}
