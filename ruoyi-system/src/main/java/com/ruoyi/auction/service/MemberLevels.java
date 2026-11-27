package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;

public final class MemberLevels {
    public static final String CONFIG_KEY = "member.levels";
    public static final String DEFAULTS = "[{\"published\":0,\"sold\":0},{\"published\":5,\"sold\":1},{\"published\":20,\"sold\":5},{\"published\":50,\"sold\":20},{\"published\":100,\"sold\":50}]";
    private MemberLevels() { }
    public static List<Map<String,Object>> rules(Object raw) {
        Object value = raw == null ? DEFAULTS : raw;
        try { if (value instanceof String) value = JSON.parseArray((String)value); }
        catch (RuntimeException e) { throw new ServiceException("会员等级配置格式不正确"); }
        if (!(value instanceof List) || ((List<?>)value).size() != 5) throw new ServiceException("请设置1～5星的五个等级");
        List<Map<String,Object>> result = new ArrayList<>();
        int lastPublished = -1, lastSold = -1;
        for (Object row : (List<?>)value) {
            if (!(row instanceof Map)) throw new ServiceException("会员等级配置格式不正确");
            Map<?,?> rule = (Map<?,?>)row;
            int published = threshold(rule.get("published")), sold = threshold(rule.get("sold"));
            if (result.isEmpty() && (published != 0 || sold != 0)) throw new ServiceException("1星起始条件必须为0");
            if (published < lastPublished || sold < lastSold || (published == lastPublished && sold == lastSold))
                throw new ServiceException("等级门槛必须逐级增加，发布数和卖出件数均不能递减");
            Map<String,Object> clean = new LinkedHashMap<>();
            clean.put("published", published); clean.put("sold", sold); result.add(clean);
            lastPublished = published; lastSold = sold;
        }
        return result;
    }
    private static int threshold(Object value) {
        try {
            int count = new BigDecimal(String.valueOf(value)).intValueExact();
            if (count < 0 || count > 1000000) throw new ArithmeticException();
            return count;
        } catch (RuntimeException e) { throw new ServiceException("等级门槛须为0～1000000的整数"); }
    }
    public static Map<String,Object> progress(Map<String,Object> counts, Object config) {
        List<Map<String,Object>> rules = rules(config);
        long published = ((Number)counts.get("publishedCount")).longValue(), sold = ((Number)counts.get("soldCount")).longValue();
        int level = 1;
        for (int i=0; i<rules.size(); i++) if (published >= ((Number)rules.get(i).get("published")).longValue()
                && sold >= ((Number)rules.get(i).get("sold")).longValue()) level = i+1;
        Map<String,Object> result = new LinkedHashMap<>(counts);
        result.put("level", level); result.put("rules", rules);
        return result;
    }
}
