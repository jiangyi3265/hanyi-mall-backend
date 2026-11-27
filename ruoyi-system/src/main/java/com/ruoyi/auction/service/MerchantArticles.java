package com.ruoyi.auction.service;

import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Merchant-owned submissions. Only the existing admin review workflow can publish. */
@Service
public class MerchantArticles
{
    @Autowired private AuctionAppService app;
    @Autowired private AuctionMapper mapper;
    private static final List<String> EDITABLE = Arrays.asList("draft", "rejected", "offline");

    private Map<String,Object> merchant(Long userId)
    {
        Map<String,Object> value=mapper.selectMerchantByUser(userId);
        if(value==null || !"approved".equals(value.get("status")))
            throw new ServiceException("入驻审核通过后才可发布艺术动态",403);
        return value;
    }

    public Map<String,Object> list(String token,String status,int page)
    {
        Long userId=app.userId(token); merchant(userId);
        if(status!=null && !status.isEmpty() && !Arrays.asList("draft","pending","published","rejected","offline").contains(status))
            throw new ServiceException("文章状态不正确");
        if(page<1 || page>10000) throw new ServiceException("页码不正确");
        Map<String,Object> q=new HashMap<>();
        q.put("userId",userId);q.put("status",status);q.put("offset",(page-1)*20);
        List<Map<String,Object>> items=mapper.selectMerchantArticles(q);
        Map<String,Object> result=new HashMap<>();
        result.put("hasMore",items.size()>20);result.put("items",items.subList(0,Math.min(20,items.size())));
        return result;
    }

    public Map<String,Object> detail(String token,Long id)
    {
        Long userId=app.userId(token);merchant(userId);
        Map<String,Object> row=mapper.selectContentById(id);
        own(row,userId);row.put("canEdit",EDITABLE.contains(String.valueOf(row.get("status"))));
        return row;
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> submit(String token,Long id,Map<String,Object> body)
    {
        Long userId=app.userId(token);Map<String,Object> seller=merchant(userId);
        if(id!=null)
        {
            mapper.lockContent(id);
            Map<String,Object> current=mapper.selectContentById(id);own(current,userId);
            if(!EDITABLE.contains(String.valueOf(current.get("status"))))
                throw new ServiceException("审核中或已发布的文章暂不可修改，请等待审核结果");
            requireVersion(current,body.get("expectedSubmissionVersion"));
        }
        Map<String,Object> row=new HashMap<>();
        row.put("contentId",id);row.put("submitterUserId",userId);
        row.put("title",text(body.get("title"),150,"文章标题",true));
        row.put("content",text(body.get("content"),10000,"文章正文",true));
        row.put("summary",text(body.get("summary"),500,"文章摘要",false));
        // Identity, type and workflow fields are always derived on the server.
        String author=String.valueOf(seller.get("name"));
        row.put("author",author.substring(0,Math.min(author.length(),80)));
        Object raw=body.get("images");
        if(!(raw instanceof List) || ((List<?>)raw).isEmpty() || ((List<?>)raw).size()>8)
            throw new ServiceException("请上传1～8张文章图片，首张作为封面");
        List<String> images=new ArrayList<>();
        for(Object item:(List<?>)raw)
        {
            String url=text(item,255,"图片地址",true);
            if(!url.matches("^/profile/upload/[A-Za-z0-9_./-]+\\.(?i:png|jpe?g|webp|gif|bmp)$") || url.contains(".."))
                throw new ServiceException("请使用上传按钮选择文章图片");
            if(images.contains(url)) throw new ServiceException("文章图片不可重复");
            images.add(url);
        }
        row.put("coverImage",images.get(0));row.put("galleryImages",JSON.toJSONString(images));
        if(id==null) mapper.insertMerchantArticle(row);
        else if(mapper.resubmitMerchantArticle(row)!=1) throw new ServiceException("文章状态已变化，请刷新后重试");
        return detail(token,((Number)row.get("contentId")).longValue());
    }

    public static void requireVersion(Map<String,Object> row,Object expected)
    {
        if(expected==null || !String.valueOf(row.get("submissionVersion")).equals(String.valueOf(expected)))
            throw new ServiceException("文章已更新，请重新打开最新稿件后处理");
    }
    private static void own(Map<String,Object> row,Long userId)
    {
        if(row==null || !"article".equals(row.get("contentType")) || !String.valueOf(userId).equals(String.valueOf(row.get("submitterUserId"))))
            throw new ServiceException("文章不存在或无权访问",403);
    }
    private static String text(Object raw,int limit,String label,boolean required)
    {
        if(raw!=null && !(raw instanceof String)) throw new ServiceException(label+"格式不正确");
        String value=raw==null?"":String.valueOf(raw).trim();
        if(required && value.isEmpty()) throw new ServiceException("请填写"+label);
        if(value.length()>limit) throw new ServiceException(label+"不能超过"+limit+"个字");
        return value;
    }
}
