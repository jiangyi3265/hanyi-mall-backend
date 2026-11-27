package com.ruoyi.auction.service;

import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;

/** Server-managed choices. Codes remain stable when display names change. */
public final class MerchantTypes {
    public static final String KEY = "merchant.types";
    public static final String ART_KEY = "merchant.art_types";
    public static final String DEFAULTS = "[{\"value\":\"artist\",\"label\":\"艺术家\"},{\"value\":\"institution\",\"label\":\"艺术机构\"},{\"value\":\"merchant\",\"label\":\"艺术品商家\"},{\"value\":\"collector\",\"label\":\"个人藏家\"}]";
    public static final String ART_DEFAULTS = "[{\"value\":\"painting\",\"label\":\"国画\"},{\"value\":\"oil\",\"label\":\"油画\"},{\"value\":\"porcelain\",\"label\":\"瓷画\"},{\"value\":\"calligraphy\",\"label\":\"书法\"},{\"value\":\"craft\",\"label\":\"工艺品\"},{\"value\":\"other\",\"label\":\"其他\"}]";
    public static List<Map<String,Object>> read(String raw, String defaults) {
        try {
            List<?> rows = JSON.parseArray(raw == null ? defaults : raw);
            if (rows == null || rows.isEmpty() || rows.size()>20) throw new IllegalArgumentException();
            Set<String> codes=new HashSet<>(), labels=new HashSet<>();
            List<Map<String,Object>> result=new ArrayList<>();
            for(Object row:rows) {
                Map<?,?> item=(Map<?,?>)row;
                if (!(item.get("value") instanceof String) || !(item.get("label") instanceof String)) throw new IllegalArgumentException();
                String code=String.valueOf(item.get("value")), label=String.valueOf(item.get("label")).trim();
                if(!code.matches("[a-z][a-z0-9_]{0,19}") || label.isEmpty() || label.equals("null") || label.length()>20 || !codes.add(code) || !labels.add(label)) throw new IllegalArgumentException();
                Map<String,Object> option=new LinkedHashMap<>(); option.put("value",code); option.put("label",label); result.add(option);
            }
            return result;
        } catch(Exception e) { throw new ServiceException("类型配置必须为不重复的value/label选项列表，编码使用小写英文，名称最多20字"); }
    }
    public static boolean contains(String raw,String defaults,String code) { return read(raw,defaults).stream().anyMatch(x -> code.equals(x.get("value"))); }
}
