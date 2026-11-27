package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import com.ruoyi.common.exception.ServiceException;

/** Domain rules kept independent of transport and provider SDKs. */
public final class LiveRules {
    public static final String TERMS_VERSION="live-20261026-v1";
    private LiveRules() { }
    // auc_auction.end_time has whole-second precision. Truncate explicitly so MySQL
    // cannot round the reset up to an extra eleventh displayed second.
    public static long extendedEnd(long end,long now) { return end>now && end-now<=10_000 ? Math.floorDiv(now+10_000,1000)*1000 : end; }
    public static BigDecimal money(Object raw) {
        try {BigDecimal value=new BigDecimal(String.valueOf(raw)).setScale(2,java.math.RoundingMode.UNNECESSARY);
            require(value.signum()>0&&value.compareTo(new BigDecimal("9999999.99"))<=0,"金额须为0.01至9999999.99元，最多两位小数");return value;
        } catch(NumberFormatException|ArithmeticException e) {throw new ServiceException("金额格式不正确");}
    }
    public static int integer(Object raw,int min,int max) {
        try {int n=Integer.parseInt(String.valueOf(raw));require(n>=min&&n<=max,"数值超出允许范围");return n;}
        catch(NumberFormatException e) {throw new ServiceException("请输入整数");}
    }
    public static long id(Object raw) {try {long n=Long.parseLong(String.valueOf(raw));require(n>0,"编号无效");return n;}catch(NumberFormatException e){throw new ServiceException("编号无效");} }
    public static boolean yes(Object raw) {return Boolean.TRUE.equals(raw)||"1".equals(String.valueOf(raw));}
    public static String text(Object raw,int max,boolean required) {String s=raw==null?"":raw.toString().trim();require(s.length()<=max&&(!required||!s.isEmpty()),"文本为空或超过长度限制");return s;}
    public static String mask(Object raw) {String n=raw==null?"藏友":raw.toString();return n.isEmpty()?"藏友***":new String(Character.toChars(n.codePointAt(0)))+"***";}
    public static Map<String,Object> map(Object... pairs) {Map<String,Object> m=new LinkedHashMap<>();for(int i=0;i<pairs.length;i+=2)m.put(pairs[i].toString(),pairs[i+1]);return m;}
    public static void require(boolean condition,String message) {if(!condition)throw new ServiceException(message);}
    public static long epoch(Object raw) {
        if(raw instanceof java.util.Date)return ((java.util.Date)raw).getTime();
        if(raw instanceof java.time.LocalDateTime)return TimestampValue((java.time.LocalDateTime)raw);
        return 0;
    }
    private static long TimestampValue(java.time.LocalDateTime raw) {return java.sql.Timestamp.valueOf(raw).getTime();}
}
