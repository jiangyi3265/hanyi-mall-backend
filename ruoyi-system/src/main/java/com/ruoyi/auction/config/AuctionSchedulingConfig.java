package com.ruoyi.auction.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 商城后台调度默认开启；迁移预验收时可关闭，避免推进拍卖、订单及外部服务任务。 */
@Configuration
@ConditionalOnProperty(prefix = "auction.scheduling", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableScheduling
public class AuctionSchedulingConfig
{
}
