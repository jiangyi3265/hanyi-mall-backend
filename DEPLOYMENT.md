# 生产启动配置

生产环境请启用 `prod,druid` Profile，并通过部署平台注入以下敏感环境变量：

- `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`
- `RUOYI_TOKEN_SECRET`（使用高熵、独立的随机值）
- `REDIS_HOST`、`REDIS_PORT`，以及需要时的 `REDIS_PASSWORD`
- `AUCTION_PAYMENT_CALLBACK_SECRET`
- `RUOYI_UPLOAD_PATH`

示例：`SPRING_PROFILES_ACTIVE=prod,druid`。生产 Profile 默认关闭 Swagger、Druid 控制台、热重载和多语句 SQL；缺少数据库或令牌环境变量时会启动失败，避免开发默认值进入生产环境。
