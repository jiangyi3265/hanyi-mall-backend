package com.ruoyi.auction.service;

import java.lang.reflect.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import static com.ruoyi.auction.service.TradeTermsChecks.*;

/** Exercises real creation entry points against an in-memory mapper, no service/database connection. */
public final class AuctionDepositChecks
{
    static int writes;
    static Map<String,Object> saved;
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception
    {
        Map<String,Object> goods = map("goodsId",6L,"merchantId",3L,"goodsType","auction","auditStatus","approved","status","on_sale","stock",1,"price","20.00","tradeTerms",terms("free"));
        Map<String,Object> configuration = config("paid"); configuration.put("base","goods_price");
        AuctionMapper mapper = (AuctionMapper)Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),new Class[]{AuctionMapper.class},(p,m,a)-> {
            switch(m.getName()) {
                case "selectUserByToken": return map("userId",1L,"status",1);
                case "selectMerchantByUser": return map("merchantId",3L,"status","approved");
                case "lockGoodsById": return new HashMap<>(goods);
                case "lockActiveAuctionForGoods": return null;
                case "selectTradeRulesConfig": return JSON.toJSONString(configuration);
                case "insertSellerAuction": writes++; saved=new HashMap<>((Map<String,Object>)a[0]); return 1;
                case "insertAdminResource":
                    writes++; saved=new HashMap<>();
                    for (Map<String,Object> f:(List<Map<String,Object>>)((Map<?,?>)a[0]).get("fields")) saved.put(String.valueOf(f.get("name")),f.get("value"));
                    return 1;
                default: throw new AssertionError("Unexpected mapper call: "+m.getName());
            }
        });
        AuctionAppService seller=service(AuctionAppService.class,mapper);
        AuctionAdminService admin=service(AuctionAdminService.class,mapper);
        Map<String,Object> body=map("goodsId",6L,"startPrice","10","bidIncrement","1","startTime",LocalDateTime.now().plusHours(1).withNano(0).toString(),"endTime",LocalDateTime.now().plusHours(2).withNano(0).toString());
        for (String ratio:Arrays.asList("100","4.99","20.01","0","-1","10.001")) {
            body.put("depositRatio",ratio);
            reject(()->seller.createSellerAuction("fixture",body));
            reject(()->admin.create("auctions",body));
        }
        body.remove("depositRatio"); body.put("depositAmount","100");
        reject(()->seller.createSellerAuction("fixture",body)); reject(()->admin.create("auctions",body));
        body.put("depositRatio","20"); // Even a valid ratio must not let forged 100 yuan silently succeed.
        reject(()->seller.createSellerAuction("fixture",body)); reject(()->admin.create("auctions",body));
        equal(writes,0);
        body.remove("depositAmount");
        for(String ratio:Arrays.asList("5","20","10.25")) {
            body.put("depositRatio",ratio);
            BigDecimal expected=new BigDecimal("20").multiply(new BigDecimal(ratio)).divide(new BigDecimal("100"));
            seller.createSellerAuction("fixture",body); money(saved.get("depositAmount"),expected.toPlainString());
            admin.create("auctions",body); money(saved.get("deposit_amount"),expected.toPlainString());
        }
        equal(writes,6);
        configuration.put("base","start_price"); body.put("depositRatio","20");
        seller.createSellerAuction("fixture",body); money(saved.get("depositAmount"),"2.00");
        configuration.put("enabled",false);
        reject(()->seller.createSellerAuction("fixture",body)); reject(()->admin.create("auctions",body));
        equal(writes,7);
        System.out.println("PASS: seller/admin reject 100, invalid ratios, stale amount-only and forged requests before INSERT; 5/20/10.25% valid, configured base respected");
    }
}
