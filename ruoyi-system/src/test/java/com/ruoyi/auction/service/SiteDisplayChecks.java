package com.ruoyi.auction.service;
import java.util.*;
import com.alibaba.fastjson2.JSON;
public class SiteDisplayChecks {
    static void equal(Object a,Object b){if(!Objects.equals(a,b))throw new AssertionError(a+" != "+b);}
    static void rejects(String input){try{SiteDisplay.read(input);}catch(RuntimeException e){return;}throw new AssertionError("Expected invalid input rejection");}
    public static void main(String[] args){
        Map<String,Object> legacy=SiteDisplay.read("{\"siteName\":\"翰艺商城\",\"labels\":{\"官方藏品店\":\"官方旗舰店\"}}");
        equal(legacy.get("siteName"),"翰艺商城");
        String input="{\"siteName\":\"新品牌\",\"labels\":{\"官方藏品店\":\"品牌旗舰店\",\"同类产品\":\"相关推荐\"},\"english\":{\"siteName\":\"New Brand\",\"tagline\":\"New introduction\",\"labels\":{\"官方藏品店\":\"Flagship Store\",\"同类产品\":\"Related Picks\"}},\"images\":{\"giftBanner\":\"/profile/banner.jpg\"}}";
        Map<String,Object> result=SiteDisplay.read(input);
        equal(result,SiteDisplay.read(JSON.toJSONString(result)));
        equal(((Map)result.get("labels")).get("同类产品"),"相关推荐");
        equal(((Map)result.get("english")).get("siteName"),"New Brand");
        equal(((Map)((Map)result.get("english")).get("labels")).get("官方藏品店"),"Flagship Store");
        equal(((Map)((Map)result.get("english")).get("labels")).get("同类产品"),"Related Picks");
        equal(SiteDisplay.giftBanner(input),"/profile/banner.jpg");
        Map<String,Object> both=Map.of("images", Map.of("giftBanner","/profile/gift.webp","categoryBanner","/profile/category.jpg"));
        equal(SiteDisplay.read(both).get("images"),both.get("images"));
        equal(SiteDisplay.giftBanner(both),"/profile/gift.webp");
        equal(SiteDisplay.read(Map.of("images", Map.of("categoryBanner","","giftBanner","/profile/gift.webp"))).get("images"),Map.of("giftBanner","/profile/gift.webp"));
        rejects("{\"images\":{\"categoryBanner\":\"/profile/file.txt\"}}");
        rejects("{\"images\":{\"unknownBanner\":\"/profile/file.jpg\"}}");
        rejects("{\"english\":\"bad\"}");rejects("{\"english\":{\"labels\":[]}}");
        rejects("{\"english\":{\"labels\":{\"unknown-key\":\"Unknown\"}}}");
        rejects("{\"english\":{\"siteName\":\"<script>\"}}");
        rejects("{\"english\":{\"siteName\":\""+String.join("",Collections.nCopies(121,"a"))+"\"}}");
        equal(((Map)SiteDisplay.read("{\"english\":{\"siteName\":\"  \"}}").get("english")).get("siteName"),"");
        System.out.println("PASS: bilingual settings roundtrip, legacy compatibility, banner preservation and invalid input rejection");
    }
}
