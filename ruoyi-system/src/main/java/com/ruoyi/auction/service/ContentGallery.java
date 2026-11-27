package com.ruoyi.auction.service;

import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;

/** Ordered public images, shared by exhibition banners and qualification documents. */
public final class ContentGallery {
    private ContentGallery() { }
    public static String normalize(Object raw) {
        Object value = raw;
        if (value == null || "".equals(value)) return "[]";
        try { if (value instanceof String) value = JSON.parseArray((String) value); }
        catch (RuntimeException e) { throw new ServiceException("图片列表格式不正确"); }
        if (!(value instanceof List) || ((List<?>) value).size() > 9)
            throw new ServiceException("最多上传9张图片");
        List<String> urls = new ArrayList<>();
        for (Object item : (List<?>) value) {
            if (!(item instanceof String)) throw new ServiceException("图片地址无效");
            String url = ((String)item).trim();
            if (url.length() > 255 || !url.matches("(?i)^(https?://[^\\s]+|/profile/[^\\s]+)\\.(png|jpe?g|webp)(\\?[^\\s]*)?$"))
                throw new ServiceException("请上传有效的PNG、JPG或WebP图片");
            if (!urls.contains(url)) urls.add(url);
        }
        return JSON.toJSONString(urls);
    }
}
