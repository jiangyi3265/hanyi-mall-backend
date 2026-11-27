package com.ruoyi.auction.service;

import java.util.*;
import com.ruoyi.common.exception.ServiceException;

public final class MerchantProfile {
    private MerchantProfile() { }
    public static Map<String,Object> normalize(Map<String,Object> current,Map<String,Object> body) {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("merchantId",current.get("merchantId"));
        String[] fields={"name","logo","coverImage","videoUrl","contactName","contactPhone","region","introduction"};
        int[] limits={100,255,255,255,50,20,100,10000};
        for(int i=0;i<fields.length;i++) {
            Object raw=body.containsKey(fields[i]) ? body.get(fields[i]) : current.get(fields[i]);
            String value=raw==null ? "" : String.valueOf(raw).trim();
            if(value.length()>limits[i]) throw new ServiceException("店铺资料超出长度限制："+fields[i]);
            result.put(fields[i],value);
        }
        if(String.valueOf(result.get("name")).isEmpty()) throw new ServiceException("请输入店铺名称");
        String phone=String.valueOf(result.get("contactPhone"));
        if(!phone.isEmpty() && !phone.matches("1[3-9]\\d{9}")) throw new ServiceException("请输入正确的11位联系电话");
        result.put("videoUrl",GoodsParameters.video(result.get("videoUrl")));
        return result;
    }
}
