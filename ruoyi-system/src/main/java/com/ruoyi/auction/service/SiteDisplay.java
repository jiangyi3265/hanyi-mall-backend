package com.ruoyi.auction.service;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StreamUtils;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.util.*;

public final class SiteDisplay {
    public static final String KEY="site.display";
    public static final String DEFAULT_GIFT_BANNER="66768ac181ec7.jpg";
    private static final List<Map> CATALOG = loadCatalog();
    public static final Set<String> LABELS = labelKeys();
    private SiteDisplay() {}
    private static List<Map> loadCatalog() {
        try (InputStream stream = new ClassPathResource("auction/site-display-catalog.json").getInputStream()) {
            return JSON.parseArray(StreamUtils.copyToString(stream, StandardCharsets.UTF_8), Map.class);
        } catch (Exception e) { throw new IllegalStateException("网站名称目录加载失败", e); }
    }
    private static Set<String> labelKeys() {
        Set<String> result = new LinkedHashSet<>();
        for (Map group : CATALOG) for (Object key : (List<?>)group.get("labels")) result.add(String.valueOf(key));
        return Collections.unmodifiableSet(result);
    }
    public static List<Map> catalog() { return CATALOG; }
    public static Map<String,Object> read(Object raw) {
        Map<?,?> input;
        try { input=raw instanceof Map?(Map<?,?>)raw:JSON.parseObject(raw==null?"{}":String.valueOf(raw)); }
        catch(RuntimeException e) { throw new ServiceException("网站名称与栏目配置格式不正确"); }
        if(input==null) throw new ServiceException("网站名称与栏目配置不能为空");
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("siteName",text(input.get("siteName"),"翰艺拍卖",40));
        // Empty value follows siteName, including subsequent changes to siteName.
        result.put("adminName",optionalText(input.get("adminName"),60));
        result.put("tagline",text(input.get("tagline"),"翰艺拍卖，让古物流通，让收藏简单｜海南自贸港艺术品线上竞价平台",120));
        Object supplied=input.get("labels");
        if(supplied!=null && !(supplied instanceof Map)) throw new ServiceException("栏目名称须为名称配置对象");
        Map<?,?> rawLabels=supplied==null?Collections.emptyMap():(Map<?,?>)supplied;
        Map<String,Object> labels=new LinkedHashMap<>();
        for(Map.Entry<?,?> entry:rawLabels.entrySet()) {
            String key=String.valueOf(entry.getKey());
            if(!LABELS.contains(key)) throw new ServiceException("不支持的栏目名称："+key);
            String value=optionalText(entry.getValue(),40);
            if(!value.isEmpty() && !value.equals(key)) labels.put(key,value);
        }
        result.put("labels",labels);
        Object suppliedEnglish=input.get("english");
        if(suppliedEnglish!=null && !(suppliedEnglish instanceof Map)) throw new ServiceException("英文名称须为名称配置对象");
        Map<?,?> rawEnglish=suppliedEnglish==null?Collections.emptyMap():(Map<?,?>)suppliedEnglish;
        Map<String,Object> english=new LinkedHashMap<>();
        english.put("siteName",optionalText(rawEnglish.get("siteName"),120));
        english.put("tagline",optionalText(rawEnglish.get("tagline"),360));
        Object suppliedEnglishLabels=rawEnglish.get("labels");
        if(suppliedEnglishLabels!=null && !(suppliedEnglishLabels instanceof Map)) throw new ServiceException("英文栏目名称须为名称配置对象");
        Map<?,?> rawEnglishLabels=suppliedEnglishLabels==null?Collections.emptyMap():(Map<?,?>)suppliedEnglishLabels;
        Map<String,Object> englishLabels=new LinkedHashMap<>();
        for(Map.Entry<?,?> entry:rawEnglishLabels.entrySet()) {
            String key=String.valueOf(entry.getKey());
            if(!LABELS.contains(key)) throw new ServiceException("不支持的英文栏目名称："+key);
            String value=optionalText(entry.getValue(),140);
            if(!value.isEmpty()) englishLabels.put(key,value);
        }
        english.put("labels",englishLabels);
        result.put("english",english);
        Object suppliedImages=input.get("images");
        if(suppliedImages!=null && !(suppliedImages instanceof Map)) throw new ServiceException("专区横幅须为图片配置对象");
        Map<?,?> rawImages=suppliedImages==null?Collections.emptyMap():(Map<?,?>)suppliedImages;
        Map<String,Object> images=new LinkedHashMap<>();
        for(Map.Entry<?,?> entry:rawImages.entrySet()) {
            String key=String.valueOf(entry.getKey());
            if(!Arrays.asList("categoryBanner", "giftBanner", "approvedMerchantBanner").contains(key)) throw new ServiceException("不支持的专区横幅");
            String image=image(entry.getValue());
            if(!image.isEmpty()) images.put(key,image);
        }
        result.put("images",images);
        Object suppliedFooter=input.get("footer");
        if(suppliedFooter!=null && !(suppliedFooter instanceof Map)) throw new ServiceException("页脚信息须为配置对象");
        Map<?,?> rawFooter=suppliedFooter==null?Collections.emptyMap():(Map<?,?>)suppliedFooter;
        Map<String,Object> footer=new LinkedHashMap<>();
        for(String key:Arrays.asList("domain","filing","company","hotline","copyright"))
            footer.put(key,optionalText(rawFooter.get(key),200));
        String hotline=String.valueOf(footer.get("hotline"));
        if(!hotline.isEmpty()&&!hotline.matches("[0-9+() -]{3,40}")) throw new ServiceException("客服电话请填写电话号码");
        result.put("footer",footer); return result;
    }
    public static String giftBanner(Object raw) {
        Object image=((Map<?,?>)read(raw).get("images")).get("giftBanner");
        return image==null?DEFAULT_GIFT_BANNER:String.valueOf(image);
    }
    private static String image(Object value) {
        if(value==null) return "";
        if(!(value instanceof String)) throw new ServiceException("专区横幅须为图片地址");
        String image=((String)value).trim();
        if(image.isEmpty()) return "";
        if(image.length()>1000 || image.matches("(?s).*[<>\\p{Cntrl}].*") || image.contains("\\") || image.contains(".."))
            throw new ServiceException("专区横幅图片地址不正确");
        try {
            URI uri=new URI(image);
            boolean upload=image.startsWith("/profile/") && uri.getQuery()==null && uri.getFragment()==null;
            boolean external=("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost()!=null && uri.getUserInfo()==null;
            if(!(upload || external) || uri.getPath()==null || !uri.getPath().matches("(?i).+\\.(png|jpe?g|webp)$"))
                throw new IllegalArgumentException();
        } catch(Exception e) { throw new ServiceException("请上传 PNG、JPG 或 WebP 格式的专区横幅"); }
        return image;
    }
    private static String optionalText(Object value,int max) {
        return value==null || value instanceof String && ((String)value).trim().isEmpty()?"":text(value,"",max);
    }
    private static String text(Object value,String fallback,int max) {
        if(value==null) return fallback;
        if(!(value instanceof String)) throw new ServiceException("名称须为普通文本");
        String text=((String)value).trim();
        if(text.isEmpty() || text.length()>max || text.matches("(?s).*[<>\\p{Cntrl}].*")) throw new ServiceException("名称须为1至"+max+"字的普通文本");
        return text;
    }
}
