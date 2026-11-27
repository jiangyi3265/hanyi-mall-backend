package com.ruoyi.auction.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** Administrator-only writes; the merchant endpoint retains its ownership check. */
public interface PlatformPosterMapper {
    @Insert("INSERT INTO auc_app_config(config_key,config_value,value_type,description,is_secret,updated_by) "
        + "VALUES('site.poster',#{config},'json','首页二维码海报',0,#{operator}) "
        + "ON DUPLICATE KEY UPDATE config_value=VALUES(config_value),updated_by=VALUES(updated_by),updated_at=NOW()")
    int saveHome(@Param("config") String config,@Param("operator") String operator);

    @Update("UPDATE auc_merchant SET poster_config=#{config},updated_at=NOW() WHERE merchant_id=#{id} AND status='approved'")
    int saveOfficial(@Param("id") Long id,@Param("config") String config);
}
