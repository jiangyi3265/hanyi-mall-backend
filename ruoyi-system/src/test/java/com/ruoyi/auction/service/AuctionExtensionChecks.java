package com.ruoyi.auction.service;

import java.util.*;
import java.lang.reflect.Proxy;
import com.ruoyi.auction.mapper.AuctionMapper;
import static com.ruoyi.auction.service.TradeTermsChecks.*;

public final class AuctionExtensionChecks {
    static Date at(long seconds) { return new Date(seconds * 1000); }
    static void deadline(long original,long current,long bid,long expected) {
        equal(AuctionExtension.nextEnd(at(original),at(current),at(bid)),at(expected));
    }
    public static void main(String[] args) throws Exception {
        deadline(3600,3600,3299,3600); // Outside five minutes.
        deadline(3600,3600,3300,3600); // Exactly five minutes: never shorten/add another five.
        deadline(3600,3600,3480,3780); // 21:58 -> 22:03.
        deadline(3600,3780,3600,3900); // 22:00 -> 22:05.
        deadline(3600,3900,3899,4199); // Repeated rolling window.
        deadline(3600,5350,5330,5400); // Hard cap original + 30 minutes.
        deadline(3600,5400,5399,5400);
        deadline(3600,3600,3600,3600); // Expired bids cannot revive the auction.
        deadline(3600,3600,3601,3600);
        equal(AuctionExtension.nextEnd(null,at(3600),at(3480)),at(3780));
        long end=3600;
        for(int i=0;i<100;i++) { end=AuctionExtension.nextEnd(at(3600),at(end),at(end-1)).getTime()/1000; if(end>5400)throw new AssertionError("Cap escaped"); }
        equal(end,5400L);
        equal(AuctionExtension.hasEnded(java.time.LocalDateTime.now().minusMinutes(1),new Date()),true);
        equal(AuctionExtension.hasEnded(java.time.LocalDateTime.now().plusMinutes(1),new Date()),false);
        // Stale scheduler candidate must not finish after the bidder extends it under lock.
        AuctionMapper mapper=(AuctionMapper)Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),new Class[]{AuctionMapper.class},(p,m,a)->{
            switch(m.getName()) {
                case "selectAuctionsToStart": return Collections.emptyList();
                case "selectAuctionsToFinish": return Arrays.asList(map("auctionId",1L));
                case "lockAuctionById": return map("auctionId",1L,"status","running","endTime",new Date(System.currentTimeMillis()+60000));
                default: throw new AssertionError("Premature settlement: "+m.getName());
            }
        });
        service(AuctionLifecycleService.class,mapper).advanceAuctions();
        System.out.println("PASS: 12 extension boundary/cap/legacy/scheduler-race checks (including 100 repeated windows)");
    }
}
