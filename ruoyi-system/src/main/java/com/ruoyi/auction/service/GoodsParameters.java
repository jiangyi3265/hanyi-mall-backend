package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import com.ruoyi.common.exception.ServiceException;

/** Shared seller/admin rules. Never invent measurements for legacy records. */
public final class GoodsParameters
{
    public static final List<String> CATEGORIES = Collections.unmodifiableList(Arrays.asList(
            "国画", "油画", "书法", "版画", "雕塑", "陶瓷", "工艺品", "杂项类"));
    private GoodsParameters() { }
    public static String video(Object value)
    {
        String url = value == null ? "" : String.valueOf(value).trim();
        if (url.isEmpty()) return null;
        if (url.length() > 255 || !url.matches("(?i)^(https?://[^\\s]+|/profile/[^\\s]+)\\.(mp4|webm|mov|m4v)(\\?[^\\s]*)?$"))
            throw new ServiceException("请上传有效的藏品视频（MP4、WebM、MOV、M4V）");
        return url;
    }
    public static String images(Object raw)
    {
        List<String> value = imageList(raw);
        if (value.isEmpty() || value.size() > 8) throw new ServiceException("请上传1～8张藏品图片，首张作为封面");
        return com.alibaba.fastjson2.JSON.toJSONString(value);
    }

    /** Optional ordered detail gallery. Upload size is checked per file, without a picture-count cap. */
    public static String detailImages(Object raw)
    {
        List<String> urls = imageList(raw);
        for (String url : urls)
        {
            if (!url.matches("(?i)^(https?://[^\\s]+|/profile/[^\\s]+)\\.(png|jpe?g|gif|bmp|webp|avif)(\\?[^\\s]*)?$"))
                throw new ServiceException("请上传有效的详情图片");
            try
            {
                java.net.URI uri = new java.net.URI(url);
                String path = uri.getPath();
                if (uri.getRawUserInfo() != null || url.indexOf('\\') >= 0
                        || (uri.isAbsolute() && uri.getHost() == null)
                        || path.indexOf('\\') >= 0 || path.chars().anyMatch(Character::isISOControl)
                        || Arrays.stream(path.split("/")).anyMatch(part -> ".".equals(part) || "..".equals(part)))
                    throw new IllegalArgumentException();
            }
            catch (java.net.URISyntaxException | IllegalArgumentException e)
            {
                throw new ServiceException("详情图片地址无效");
            }
        }
        return com.alibaba.fastjson2.JSON.toJSONString(urls);
    }

    /** Preserve legacy covers, but never silently drop pictures to meet the new limit. */
    public static void normalizeImages(Map<String, Object> goods)
    {
        List<String> list = new ArrayList<>();
        Object cover = goods.get("coverImage");
        if (cover != null && !"".equals(cover)) list.addAll(imageList(Arrays.asList(cover)));
        list.addAll(imageList(goods.get("images")));
        list = new ArrayList<>(new LinkedHashSet<>(list));
        goods.put("images", images(list));
        goods.put("coverImage", list.get(0));
    }

    private static List<String> imageList(Object raw)
    {
        Object value = raw;
        if (value == null || "".equals(value)) value = Collections.emptyList();
        if (value instanceof String) {
            try { value = com.alibaba.fastjson2.JSON.parseArray((String) value); }
            catch (RuntimeException e) { throw new ServiceException("藏品图片格式不正确"); }
        }
        if (!(value instanceof List)) throw new ServiceException("藏品图片格式不正确");
        List<String> result = new ArrayList<>();
        for (Object image : (List<?>) value) if (!(image instanceof String) || ((String)image).trim().isEmpty() || ((String)image).length() > 255)
            throw new ServiceException("藏品图片地址无效");
        else result.add((String) image);
        return new ArrayList<>(new LinkedHashSet<>(result));
    }

    public static String dimensions(Object value)
    {
        String text = value == null ? "" : String.valueOf(value).trim();
        if (text.isEmpty() || text.length() > 80) throw new ServiceException("请填写尺寸及单位，最多80个字符");
        return text;
    }

    public static BigDecimal weight(Object value)
    {
        String text = value == null ? "" : String.valueOf(value).trim();
        if (!text.matches("\\d{1,9}(\\.\\d{1,3})?"))
            throw new ServiceException("重量请按克（g）填写正数，最多3位小数");
        BigDecimal weight = new BigDecimal(text);
        if (weight.signum() <= 0) throw new ServiceException("重量必须大于0克（g）");
        return weight;
    }

    public static String category(Object value)
    {
        String text = value == null ? "" : String.valueOf(value).trim();
        if (!(value instanceof String) || text.isEmpty() || text.length()>32 || text.chars().anyMatch(Character::isISOControl)) throw new ServiceException("请选择有效的品种，名称最多32字");
        return text;
    }

    public static void validate(Map<String, Object> goods)
    {
        video(goods.get("videoUrl"));
        dimensions(goods.get("sizeText"));
        weight(goods.get("weightGrams"));
        category(goods.get("artCategory"));
    }
}
