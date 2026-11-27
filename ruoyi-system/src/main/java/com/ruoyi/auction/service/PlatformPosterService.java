package com.ruoyi.auction.service;

import java.util.LinkedHashMap;
import java.util.Map;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.mapper.PlatformPosterMapper;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlatformPosterService {
    @Autowired private AuctionMapper auction;
    @Autowired private PlatformPosterMapper posters;

    public Map<String,Object> read(String scope) {
        checkScope(scope);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("scope",scope);
        result.put("canEdit",false);
        if("home".equals(scope)) {
            result.put("name",SiteDisplay.read(auction.selectMerchantTypeConfig(SiteDisplay.KEY)).get("siteName"));
            result.put("path","/");
            result.put("config",ShopPoster.read(auction.selectMerchantTypeConfig("site.poster")));
        } else {
            Long id=PlatformShop.merchantId(auction);
            Map<String,Object> shop=auction.selectMerchantById(id);
            if(shop==null || !"approved".equals(shop.get("status"))) throw new ServiceException("官方店铺尚未开放");
            result.put("merchantId",id);
            result.put("name",shop.get("title"));
            result.put("path","/#/pages/artinst/official_store");
            result.put("config",ShopPoster.read(auction.selectShopPosterConfig(id)));
        }
        return result;
    }

    @Transactional
    public Map<String,Object> save(String scope,Map<String,Object> body,String operator) {
        checkScope(scope);
        String config=JSON.toJSONString(ShopPoster.normalize(body));
        if("home".equals(scope)) posters.saveHome(config,operator);
        else if(posters.saveOfficial(PlatformShop.merchantId(auction),config)!=1)
            throw new ServiceException("官方店铺尚未开放，海报未保存");
        return read(scope);
    }

    private void checkScope(String scope) {
        if(!"home".equals(scope) && !"official".equals(scope)) throw new ServiceException("海报类型不存在",404);
    }
}
