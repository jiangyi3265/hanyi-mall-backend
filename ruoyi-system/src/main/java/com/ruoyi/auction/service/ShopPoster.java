package com.ruoyi.auction.service;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import java.net.URI;
import java.util.*;

/** Shop-owned poster layout. QR destinations are derived from the shop, never user supplied. */
public final class ShopPoster {
    private ShopPoster() {}
    public static Map<String,Object> read(String value) {
        return normalize(value == null || value.trim().isEmpty() ? Collections.emptyMap() : JSON.parseObject(value));
    }
    public static Map<String,Object> normalize(Map<?,?> input) {
        if (input == null) throw new ServiceException("海报设置不能为空");
        for (Object key : input.keySet()) if (!Arrays.asList("backgroundImage","qrX","qrY","qrSize").contains(key))
            throw new ServiceException("不支持的海报设置");
        Object supplied=input.get("backgroundImage");
        if (supplied != null && !(supplied instanceof String)) throw new ServiceException("请重新上传广告背景图");
        String image=supplied==null?"":((String)supplied).trim();
        if (!image.isEmpty()) {
            try {
                URI uri=new URI(image);
                if (image.length()>500 || !image.startsWith("/profile/") || image.contains("..") || image.contains("\\")
                        || image.matches("(?s).*[<>\\p{Cntrl}].*") || uri.getPath().contains("..") || uri.getPath().contains("\\")
                        || uri.getPath().matches("(?s).*[<>\\p{Cntrl}].*") || uri.getQuery()!=null || uri.getFragment()!=null
                        || !uri.getPath().matches("(?i).+\\.(png|jpe?g|webp)$")) throw new IllegalArgumentException();
            } catch (Exception e) { throw new ServiceException("请重新上传广告背景图"); }
        }
        Map<String,Object> result=new LinkedHashMap<>();result.put("backgroundImage",image);
        result.put("qrX",number(input,"qrX",50,0,100));result.put("qrY",number(input,"qrY",88,0,100));
        result.put("qrSize",number(input,"qrSize",28,18,45));return result;
    }
    private static double number(Map<?,?> input,String key,double fallback,double min,double max) {
        Object value=input.get(key);if(value==null) return fallback;
        if(!(value instanceof Number)) throw new ServiceException("二维码位置或大小无效");
        double n=((Number)value).doubleValue();
        if(!Double.isFinite(n) || n<min || n>max) throw new ServiceException("二维码位置或大小无效");
        return Math.round(n*100)/100.0;
    }
}
