package com.ruoyi.auction.service;

import java.util.Map;
import com.ruoyi.auction.mapper.CommunityPostMapper;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Post removal keeps audit/media records and never changes linked goods or orders. */
@Service
public class CommunityPostService {
    @Autowired private CommunityPostMapper posts;
    @Autowired private AuctionAppService app;

    @Transactional(rollbackFor=Exception.class)
    public void deleteOwn(String token,Long id) {
        Long userId=app.userId(token);
        Map<String,Object> post=requirePost(id);
        if(!userId.equals(((Number)post.get("userId")).longValue()))
            throw new ServiceException("只能删除自己发布的动态",403);
        remove(id,post);
    }

    @Transactional(rollbackFor=Exception.class)
    public void deleteByAdmin(Long id) { remove(id,requirePost(id)); }

    @Transactional(rollbackFor=Exception.class)
    public boolean like(String token,Long id) {
        app.userId(token);
        requirePublished(id);
        return app.likePost(token,id);
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> comment(String token,Long id,Map<String,Object> body) {
        app.userId(token);
        requirePublished(id);
        return app.comment(token,id,body);
    }

    private Map<String,Object> requirePost(Long id) {
        if(id==null || id<=0) throw new ServiceException("动态不存在",404);
        Map<String,Object> post=posts.lock(id);
        if(post==null) throw new ServiceException("动态不存在",404);
        return post;
    }
    private void requirePublished(Long id) {
        if(!"published".equals(requirePost(id).get("status")))
            throw new ServiceException("动态已删除或尚未发布",404);
    }
    private void remove(Long id,Map<String,Object> post) {
        if("deleted".equals(post.get("status"))) return;
        if(posts.delete(id)!=1) throw new ServiceException("删除失败，请刷新后重试");
    }
}
