package com.ruoyi.auction.mapper;

import java.util.Map;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface CommunityPostMapper {
    @Select("SELECT post_id AS postId,user_id AS userId,status FROM auc_post WHERE post_id=#{id} FOR UPDATE")
    Map<String,Object> lock(@Param("id") Long id);

    @Update("UPDATE auc_post SET status='deleted',updated_at=NOW() WHERE post_id=#{id} AND status<>'deleted'")
    int delete(@Param("id") Long id);
}
