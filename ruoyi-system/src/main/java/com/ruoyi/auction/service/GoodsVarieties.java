package com.ruoyi.auction.service;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import java.math.BigDecimal;
import java.util.*;

/** Configured publishing choices. Stored product and order labels remain snapshots. */
public final class GoodsVarieties {
    public static final String KEY = "goods.varieties";
    private GoodsVarieties() { }
    public static List<Map<String,Object>> read(Object raw) {
        if (raw == null) {
            List<Map<String,Object>> defaults = new ArrayList<>();
            for (String name : GoodsParameters.CATEGORIES) {
                Map<String,Object> row = new LinkedHashMap<>();
                row.put("name",name); row.put("enabled",true); row.put("sortNo",defaults.size()); defaults.add(row);
            }
            return defaults;
        }
        try {
            Object value=raw instanceof String ? JSON.parse((String)raw) : raw;
            if (!(value instanceof List) || ((List<?>)value).isEmpty() || ((List<?>)value).size()>200) throw new IllegalArgumentException();
            List<Map<String,Object>> result=new ArrayList<>(); Set<String> names=new HashSet<>();
            boolean active=false;
            for(Object item:(List<?>)value) {
                Map<?,?> row=(Map<?,?>)item;
                String name=GoodsParameters.category(row.get("name"));
                if(!names.add(name.toLowerCase(Locale.ROOT)) || !(row.get("enabled") instanceof Boolean)) throw new IllegalArgumentException();
                int sort=new BigDecimal(String.valueOf(row.get("sortNo"))).intValueExact();
                if(sort<0 || sort>9999) throw new IllegalArgumentException();
                Map<String,Object> entry=new LinkedHashMap<>();entry.put("name",name);entry.put("enabled",row.get("enabled"));entry.put("sortNo",sort);result.add(entry);
                active|=Boolean.TRUE.equals(row.get("enabled"));
            }
            if(!active) throw new IllegalArgumentException();
            result.sort(Comparator.comparingInt(row -> ((Number)row.get("sortNo")).intValue()));
            return result;
        } catch(RuntimeException e) { throw new ServiceException("品种须为1至200项，名称不重复且最多32字，排序为0至9999的整数，至少启用一项"); }
    }
    public static List<String> options(Object raw) {
        List<String> names=new ArrayList<>();
        for(Map<String,Object> row:read(raw)) if(Boolean.TRUE.equals(row.get("enabled"))) names.add((String)row.get("name"));
        return names;
    }
    public static String select(Object raw,Object value,Object existing) {
        String name=GoodsParameters.category(value);
        if(!name.equals(existing) && !options(raw).contains(name)) throw new ServiceException("该品种已调整或停用，请刷新后重新选择");
        return name;
    }
}
