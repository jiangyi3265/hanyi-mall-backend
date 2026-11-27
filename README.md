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

## 三端协作开发

整套项目包含三个仓库。首次联调时，在同一个空目录执行下面的命令。目录名用于跨端测试和联合打包，保留命令末尾的目录名即可。

```bash
git clone https://github.com/jiangyi3265/hanyi-mall-backend.git RuoYi-Vue
git clone https://github.com/jiangyi3265/hanyi-mall-admin.git RuoYi-Vue3
git clone https://github.com/jiangyi3265/hanyi-mall-app.git 拍卖
```

准备 Node.js 22.12+、JDK 17、Maven 3.9 和 Python 3.10+。在管理后台目录把 `.env.production.example` 复制为 `.env.production`，然后进入后端目录执行：

```bash
cd RuoYi-Vue
python scripts/build-release.py
```

脚本安装两个前端的锁定依赖，运行跨端业务检查，编译 H5、管理后台和后端，在本仓库的 `release/` 下生成带 SHA-256 清单的交付包。微信小程序独立构建，命令见[用户端快速启动](https://github.com/jiangyi3265/hanyi-mall-app#快速启动)。

本机联调另需在独立的 MySQL 实例中准备空库 `hanyi_local` 和有权限的开发账号，启动本机 Redis 并预留 13 号库。执行下列命令初始化一次；如果已经按上方单后端流程初始化过数据库，请使用另一个空的本机实例。脚本会交互读取开发账号密码、设置后台管理员密码，并将本机配置保存到 Git 忽略的 `runtime/local-deploy/`。

```bash
python -m pip install -r deploy/requirements.txt psutil
python scripts/run-local.py init --db-user hanyi_local_app
python scripts/run-local.py start
```

打开商城 `http://127.0.0.1:5188/`，管理后台地址为 `http://127.0.0.1:5188/admin/`。Windows 也可以在后端目录双击 `start-local.cmd` 和 `stop-local.cmd` 启停，其他平台使用 `python scripts/run-local.py stop`。音视频转码功能需要 FFmpeg。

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
