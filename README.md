# 翰艺拍卖后端服务

为商城 H5、微信小程序和运营后台提供统一 API，维护竞价、订单和鉴宝业务数据。

## 项目简介

用户端通过 `/app` 接口访问拍卖专场、提交出价、支付保证金、跟踪订单或申请鉴宝。后台通过受权限控制的接口审核会员与商家、管理拍品和直播间、处理售后及业务通知。第三方支付、微信服务号、实时音视频等集成均按部署环境配置。

## 技术栈

Java、Spring Boot 2.5、Spring Security、MyBatis、MySQL 8、Redis、Maven 多模块。空库初始化使用 Python、bcrypt 和 MySQL 命令行客户端。项目已用 JDK 17 和 Maven 3.9 构建。

## 关联仓库

| 项目 | 说明 | GitHub |
| --- | --- | --- |
| hanyi-mall-backend | 后端服务 | [hanyi-mall-backend](https://github.com/jiangyi3265/hanyi-mall-backend) |
| hanyi-mall-admin | 管理后台 | [hanyi-mall-admin](https://github.com/jiangyi3265/hanyi-mall-admin) |
| hanyi-mall-app | 用户端 | [hanyi-mall-app](https://github.com/jiangyi3265/hanyi-mall-app) |

## 快速启动

1. 准备 JDK 17、Maven 3.9、Python 3.10+、MySQL 8.0.29+、mysql 客户端和 Redis。创建本机专用空数据库 `hanyi_local` 并授予开发账户相应权限，迁移需要创建触发器。把 `deploy/mysql-client.cnf.example` 复制为本机的 `mysql-client.cnf`，填写开发数据库连接参数。
2. 在仓库根目录执行以下命令，按提示设置后台管理员密码。初始化工具会检查空库、安装表结构和基础数据，并按依赖顺序执行迁移。

```bash
python -m pip install -r deploy/requirements.txt
python deploy/init-database.py --defaults-file mysql-client.cnf --database hanyi_local
mvn -B -DskipTests package
```

3. 启动前按 `.env.production.example` 在当前终端或服务管理器中设置 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`、`REDIS_HOST`、`REDIS_PORT`、`RUOYI_TOKEN_SECRET` 等变量。数据库名、用户和端口应与第一步一致。为数据加密与回调配置独立密钥；可选第三方功能按需开启。Spring Boot 从进程环境读取这些值。发布配置见 [生产启动配置](DEPLOYMENT.md)。

```bash
java -jar ruoyi-admin/target/ruoyi-admin.jar
```

默认服务端口为 8080。可从本机访问 `http://127.0.0.1:8080/captchaImage` 检查接口。

## 项目结构

| 路径 | 用途 |
| --- | --- |
| `ruoyi-admin/` | Spring Boot 入口、控制器和运行配置 |
| `ruoyi-system/` | 拍卖、直播、订单、鉴宝、通知服务及 MyBatis 映射 |
| `ruoyi-framework/`、`ruoyi-common/` | 认证授权、基础框架和通用组件 |
| `deploy/database/` | 数据库结构、基础数据和迁移脚本 |
| `sql/`、`scripts/` | 历史 SQL 和维护工具 |

## 简历描述示例

参与艺术品拍卖平台服务端开发，实现竞拍出价、保证金与订单处理，并为主播、鉴宝专家和运营人员提供基于角色权限的业务接口。
