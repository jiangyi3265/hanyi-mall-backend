# 商品与平台自营内容的英文翻译

本次增加两类公开文案的英文译文缓存：

- **商品**（`auc_goods`）：标题、副标题、详情、材质、尺寸、品种、场景、题材，共 8 个字段。
- **平台自营内容**（`auc_content` 中 `submitter_user_id IS NULL` 的行）：标题、摘要、正文，共 3 个字段。

中文原文、价格、库存、订单和结算数据不改写。个人信息、地址和聊天内容不送翻译。**商家投稿的文章与视频（`submitter_user_id IS NOT NULL`）保留中文原文，由页面标注"仅提供中文"**，详见下面的「翻译谁、不翻译谁」。

当前状态：代码支持腾讯云 TokenHub 新版翻译接口及旧版混元接口，默认关闭，尚未配置真实翻译服务凭据。隔离数据库中的浏览器验证使用预设译文，不代表已完成真实服务调用或正式上线。**商品与内容两条管线都从未在生产部署过。**

## 翻译谁、不翻译谁

区分平台自营与商家 UGC 的唯一依据是 `auc_content.submitter_user_id`：运营在后台录入的行该列为 `NULL`，商家投稿的行有值。取数 SQL（`GoodsTranslationMapper.xml` 的 `publicContent`）写死了 `submitter_user_id IS NULL AND status='published'`，所以商家文案**在数据库层面就进不了队列**，不可能因为前端传了某个 id 就被送去翻译或者占用当天配额。

| 内容 | 处理 | 理由 |
| --- | --- | --- |
| 平台资质 / 艺术展览 / 运营视频 / 平台资讯公告（`auc_content`，`submitter_user_id IS NULL`） | **翻译** title / summary / content | 平台自己发布，条数是个位到两位数，量少可控；资质页在发布说明里已经承诺支持英文 |
| 商家投稿文章、商家动态、商家投稿视频（`auc_content`，`submitter_user_id IS NOT NULL`） | **保留中文 + 页面标注** | UGC，翻译质量不可控、成本随商家数线性增长 |
| `auc_content.author`（作者 / 机构名） | **永不翻译** | 专有名词。机器翻译人名和机构名会出洋相，页面上"张三 · 128 views"这种半中半英在设计上是可接受的 |
| `auc_content.location`（展览地点） | **永不翻译** | 同上，地址是专有名词 |
| 艺术家简介 / 店铺简介 / 艺术家名 / 店铺名 / 社区动态（`auc_post`） | **保留中文 + 页面标注** | 同 UGC 口径，本轮不做 |

`author` 和 `location` 不是"暂时没做"，是**故意不放进白名单**（`GoodsTranslationText.CONTENT.fields` 只有三个字段），单元测试里有一条断言专门守这一点：翻译一条完整展览时计费字符数必须正好等于 title+summary+content，多一个字符就说明 author 或 location 漏进去了。

## 开通与配置

1. 新账号在腾讯云 TokenHub 开通翻译模型并创建专用 API Key；建议模型 `hy-mt2-plus`。腾讯云旧混元平台已经停止新增购买，见[官方迁移说明](https://cloud.tencent.com/document/product/1729/97733)。开通时需由账号所有者确认服务角色授权、平台条款和按量费用。
2. 新接入使用 [TokenHub 混元调用指南](https://cloud.tencent.com/document/product/1823/132252)中的 `https://tokenhub.tencentmaas.com/v1/api/translations`，使用 Bearer API Key；原文放在 `text` 参数，译文读取 `choices[0].message.content`。密钥不属于商品数据。
3. 将以下环境变量配置在后端服务的私有环境文件或密钥管理服务中。密钥只由服务器读取，不放到 H5、小程序、Git 仓库、日志或聊天里。

| 环境变量 | 默认值 / 说明 |
| --- | --- |
| `GOODS_TRANSLATION_ENABLED` | `false`；开通后改为 `true` |
| `GOODS_TRANSLATION_API_KEY` | 新版 TokenHub 专用 API Key，优先使用 |
| `GOODS_TRANSLATION_TOKENHUB_MODEL` | `hy-mt2-plus` |
| `GOODS_TRANSLATION_SECRET_ID` | 仅已有旧混元服务的账号需要，非新版 API Key |
| `GOODS_TRANSLATION_SECRET_KEY` | 对应旧混元 SecretKey |
| `GOODS_TRANSLATION_MODEL` | 旧混元模型 `hunyuan-translation` |
| `GOODS_TRANSLATION_DAILY_CHARACTERS` | 每日提交的原文字符上限，**本次部署请显式设为 `200000`**，见下 |

### 每日字符上限怎么定

译文按内容哈希永久缓存（`auc_goods_translation` 没有 TTL，也没有任何 DELETE），所以配额是**一次性回填成本**，不是每天都要花的钱。按 Hy-MT2-Plus 输入 0.5 元/百万 tokens 计，20 万字符一天的成本不到 0.2 元——把上限卡在 20000 省不下钱，只会让回填跨好几天，英文用户在这几天里持续看到中文。

- **代码里的默认值已经从 20000 提到 200000**（`GoodsTranslationService.java` 的 `@Value("${auction.translation.daily-character-limit:200000}")`）。
- **`ruoyi-admin/src/main/resources/application.yml:147` 的兜底值原本是 20000，会静默盖掉代码默认值；复查时已一并改成 `${GOODS_TRANSLATION_DAILY_CHARACTERS:200000}`**，两处现在一致。仍建议在部署环境显式设置 `GOODS_TRANSLATION_DAILY_CHARACTERS`，便于回填结束后不改代码就降回日常增量水平。
- 回填期想更准地定这个数，可以先量一次去重后的真实存量（`sources()` 以 SHA-256 跨所有商品去重，**不能按"逐件求和"估算**）：

  ```sql
  SELECT SUM(CHAR_LENGTH(s)) FROM (
    SELECT title AS s FROM auc_goods WHERE audit_status='approved' AND storefront_hidden=0 AND status IN('on_sale','sold_out','off_sale')
    UNION SELECT subtitle     FROM auc_goods WHERE audit_status='approved' AND storefront_hidden=0 AND status IN('on_sale','sold_out','off_sale')
    UNION SELECT description  FROM auc_goods WHERE audit_status='approved' AND storefront_hidden=0 AND status IN('on_sale','sold_out','off_sale')
    UNION SELECT material     FROM auc_goods WHERE audit_status='approved' AND storefront_hidden=0 AND status IN('on_sale','sold_out','off_sale')
    UNION SELECT size_text    FROM auc_goods WHERE audit_status='approved' AND storefront_hidden=0 AND status IN('on_sale','sold_out','off_sale')
    UNION SELECT art_category FROM auc_goods WHERE audit_status='approved' AND storefront_hidden=0 AND status IN('on_sale','sold_out','off_sale')
    UNION SELECT scene_text   FROM auc_goods WHERE audit_status='approved' AND storefront_hidden=0 AND status IN('on_sale','sold_out','off_sale')
    UNION SELECT subject_text FROM auc_goods WHERE audit_status='approved' AND storefront_hidden=0 AND status IN('on_sale','sold_out','off_sale')
  ) x WHERE s IS NOT NULL;
  ```

  回填期把上限设成该值的 5 倍以上（留出重试余量），回填完再降到日常增量水平。

  **平台自营内容与商品共用同一个日上限**（同一张 `auc_translation_usage` 表），量这个数时要把内容也加进去：

  ```sql
  SELECT SUM(CHAR_LENGTH(s)) FROM (
    SELECT title AS s FROM auc_content WHERE submitter_user_id IS NULL AND status='published'
    UNION SELECT summary FROM auc_content WHERE submitter_user_id IS NULL AND status='published'
    UNION SELECT content FROM auc_content WHERE submitter_user_id IS NULL AND status='published'
  ) x WHERE s IS NOT NULL;
  ```

  内容条数通常是个位到两位数，正文再长也就几万字符，相对商品是个小头；但如果运营录过很长的展览介绍，这一条要单独看一眼。
- 上限不能低于 1200（单个分块的字符上限），否则任何一条满额分块永远排不进预算。代码已经不会因此死锁（撞到上限时跳过该条继续下一条，而不是中止整轮），但那条分块会一直翻不出来。
- 这个值设成空串会在启动时抛 `NumberFormatException`，属启动即失败。

每日上限按数据库日期累计，多个服务实例共享数据库时共享此上限。**计量口径是"成功入库的译文字符"**：失败、被跳过、被限流的请求会把预留的字符退回（`releaseUsage`），所以配额不会被一次凭据错误或供应商抖动烧光。单条原文的浪费由"最多 5 次重试"兜底。这是应用提交字符量限制，不是腾讯云账单金额封顶，服务还应在腾讯云设置预算提醒。

配置了新版 API Key 时固定调用 TokenHub，不因鉴权失败偷偷切换到其他账户或接口。旧接口只用于已经开通旧混元服务且未配置 TokenHub API Key 的账号。

截至 2026-09-14，Hy-MT2-Plus 广州按量单价为输入 0.5 元/百万 tokens、输出 2 元/百万 tokens；实际价格和账单以[腾讯云模型价格](https://cloud.tencent.com/document/product/1823/130055)及控制台为准。验证前先确认账户及费用授权，自动批量翻译保持关闭，单独验证少量公开商品文本后再启用。

## 部署顺序

1. 备份当前后端 JAR、服务配置和数据库；保留原完成版及双语版本 Git 标签。
2. 依次执行 `sql/20260914_goods_translations.sql`（建译文缓存、用量两张表）、`sql/20260915_goods_translation_resilience.sql`（新增 `priority`、`seq` 列，`updated_at` 升到毫秒，补取任务索引）、`sql/20260915_content_translations.sql`（内容扫描索引，**只有一条 ADD KEY，没有新表新列**）。三个脚本都可重复执行。
3. 部署本次后端 JAR，**先保持翻译开关关闭**（关着时调度线程直接返回，不会扫描、不会消耗重试次数，部署本身是安全的）；检查 `/app/goods/translations?ids=实际已公开商品ID` 与 `/app/content/translations?ids=实际已发布的平台自营内容ID` 都返回正常（开关关着时 `automatic` 为 `false`、`state` 为 `unavailable`，这是对的）。
4. **开开关之前，先在服务器上单独探一次真实端点**，确认返回体结构与代码的解析一致（密钥从环境变量取，不要写进命令历史）：

   ```
   curl -s -X POST https://tokenhub.tencentmaas.com/v1/api/translations \
     -H "Authorization: Bearer $GOODS_TRANSLATION_API_KEY" \
     -H "Content-Type: application/json; charset=utf-8" \
     -d '{"model":"hy-mt2-plus","stream":false,"max_tokens":1024,"text":"青花瓷瓶","source":"zh","target":"en","context":"Art and collectibles product descriptions."}'
   ```

   必须能取到 `choices[0].message.content` 且内容是英文。`finish_reason` 缺失或取值陌生现在**不再**判为失败（只有明确的 `length` 截断和明确的拒绝才判），但如果连 `choices` 都没有，就先改解析代码再开开关。另外确认 `max_tokens` 没有被接口拒绝（返回 400 说明该参数不被支持，需要去掉）。
5. 配置服务凭据并启用，重启后端。头 10 分钟盯这两条：

   ```sql
   SELECT status,COUNT(*) FROM auc_goods_translation GROUP BY status;
   SELECT * FROM auc_translation_usage WHERE usage_day=CURRENT_DATE();
   ```

   `ready` 应该稳定增长；出现 `failed` 或 `skipped` 时看日志里的具体 message（现在带 HTTP 状态码和供应商返回体片段），判断是内容问题还是接口问题。
6. **等回填跑完（`pending` 归零）之后再发配套 H5 静态包**；小程序另外上传、审核和发布。否则英文用户看到的是列表页静默中文 + 详情页等待提示，和"功能坏了"在视觉上无法区分。两端切到 English 检查商品列表和详情，再切回中文核对原文。

所有真实支付与竞拍数据都不用于翻译测试。

## 运行方式

- 后端每 5 秒调度独立翻译线程，一轮里**先扫商品、再扫平台自营内容**：商品取已审核且未隐藏的行，内容取 `submitter_user_id IS NULL AND status='published'` 的行。两类资源**各有各的扫描游标**（一个游标会让每轮扫描在另一张表的 id 上续扫，绝大部分行永远轮不到），但**共用同一个队列、同一份配额、同一套退避**。扫描循环覆盖存量，新发布的也会加入；详情请求可以提前把对应行加入队列。
- 只接受 ID 查询，每次最多 40 个。服务从数据库读取公开内容，不提供任意文本的公开付费翻译接口。
- 两个接口的返回结构完全对称，只有 id 字段名不同（`goodsId` / `contentId`）：

  ```
  GET /app/goods/translations?ids=1,2,3
  GET /app/content/translations?ids=5,6
  { "code":200, "data": { "enabled":true, "automatic":true, "entries":[
      { "contentId":5, "source":{...}, "english":{...}, "state":"ready|pending|failed|unavailable", "notes":[] } ] } }
  ```

  请求了商家投稿、未发布或不存在的内容 id 时，**该 id 不会出现在 `entries` 里**（返回 0 条，不是返回一条空 entry）。前端据此判断"这条只提供中文"。
- **译文缓存按资源类型隔离**：哈希输入带前缀，商品是 `goods-en-v1`，内容是 `content-en-v1`。同一段中文出现在商品标题和文章标题里会各翻一次、各存一行。这是刻意的——同一句话在商品语境和资讯语境下的恰当译法未必相同，串味比多花两分钱更糟。两张表没有增加"资源类型"列，隔离完全靠哈希前缀。
- 内容的字段顺序是 title(1000) → summary(2000) → content(3000)，与商品同样先短后长。
- **不按 `content_type` 过滤**：article / exhibition / video / banner / notice / qualification 只要是平台自营且已发布就都翻。banner 和 notice 的文案很短，单独排除它们既省不下配额，又会让"为什么这条没翻"变成一个需要查代码才能回答的问题。要收窄范围，改 `publicContent` 的 WHERE，不要改前端。
- 原文按内容哈希缓存，相同文本复用译文；修改商品后按新原文重新翻译，不沿用旧文案。每个长文本分块不超过 1200 个 UTF-16 字符，一个字段全部就绪后才展示该字段的完整英文。
- **队列有优先级**：`/app/goods/translations` 请求到的商品（用户正在看的那件）入队时标 `priority=1`，后台回填扫描标 0，取任务时 `ORDER BY priority DESC,updated_at,seq`。后台已经插过的行在用户访问时会被**抬高**优先级，不会因为是 `INSERT IGNORE` 而卡在队尾。
- **同一商品内的字段有确定顺序**：`seq` 列按 title(1000) → subtitle(2000) → material(3000) → sizeText(4000) → artCategory(5000) → sceneText(6000) → subjectText(7000) → description(8000) 排，短字段先翻完，正文最后。改造前 `updated_at` 是整秒、同批分块全部并列，排序实际由 SHA-256 决定 ≈ 随机洗牌，这正是"标题转了、正文没转"的成因。
- 英文页面等待时保留原文并提示；译文准备完成后更新。页面最多自动检查约一分钟，可再次切换语言或点击 Retry 重新获取，不代表失败任务会跳过服务端重试间隔。
- 关闭自动翻译后，已缓存译文继续可读。缺少译文时展示原文，不生成拼凑译文；中文模式始终显示原始内容。

## 失败是怎么分类的（改密钥、断网之后会发生什么）

队列把失败分成三类，处理方式完全不同：

| 类型 | 判定 | 处理 | 是否消耗重试次数 | 是否消耗配额 |
| --- | --- | --- | --- | --- |
| 基础设施故障 | HTTP 401/403/408/429/5xx、连接/读取超时、DNS 失败 | 状态退回 `pending`，`attempts` 回退，按 30s→60s→120s→…→900s 退避，整轮 sweep 暂停 | 否 | 否（退还） |
| 确定性死路 | 明确截断（`finish_reason=length`）、明确拒绝（如 `sensitive`）、供应商原样把中文退回来 | 置终态 `skipped`，不再重试 | 不再重试 | 否（退还） |
| 内容级失败 | 返回体缺 `choices`、带 `error`、译文为空、其他未知异常 | 置 `failed`，30 分钟后重试，最多 5 次 | 是 | 否（退还） |

由此：

- **改错密钥不再是灾难。** 401 全程算基础设施故障，既不烧 `attempts` 也不扣配额；密钥改对后，最迟一个退避周期（≤15 分钟）内自动恢复，不需要手工 SQL。
- **原文里没有需要翻译的中日韩字符时**（纯数字/尺寸/拉丁文），直接原样入库为 `ready`，不调接口、不计费。
- **`skipped` 在接口里等价于 `failed`**（`entries[].state` 返回 `failed`），页面会展示中文原文并提示译文不可用，而不是一直停在 "Preparing"。
- 后台每小时自动做一次复位：把**6 小时以前**就用尽 5 次重试的 `failed` 行放回 `pending`（`revive()`），并打一条 warn 日志。所以历史遗留的"永久中文"会自己活过来。

### 需要手工执行的重置 SQL

**更换 `GOODS_TRANSLATION_API_KEY`、修复网络或供应商侧问题之后，必须执行一次**（不想等 6 小时自动复位、或要把终态 `skipped` 也一起放回队列时）：

```sql
-- 让所有死掉的分块重新排队
UPDATE auc_goods_translation SET status='pending',attempts=0,retry_at=NULL,lease_token=NULL
WHERE status IN ('failed','skipped') OR attempts>=5;

-- 当天配额被误扣光时清零（只影响限额计数，不影响已缓存译文）
UPDATE auc_translation_usage SET source_characters=0 WHERE usage_day=CURRENT_DATE();
```

`sql/20260915_goods_translation_resilience.sql` 的第 5 节已经对 `failed` 行做过一次同样的复位，所以首次部署不用再手工跑；上面这两条是**之后每次换密钥**时用的。

### 日志里该看什么

- `Product translation provider unavailable (HTTP 401), backing off 30s ...` —— 凭据/额度/网络问题，去查密钥和腾讯云控制台，不用动数据库。
- `Product translation job skipped permanently: Translation was truncated ...` —— 该分块的正文太长或被内容安全拦了，重试无意义，需要人工看这段原文。
- `Product translation job failed (...): ...` —— 返回体结构对不上，通常意味着要改解析代码。
- `Product translation daily budget is spent or too small: this job needs N characters and GOODS_TRANSLATION_DAILY_CHARACTERS is M ...` —— 撞到额度墙。改造前这条路径**一行日志都没有**，日志停了很容易被误读成"跑完了"。
- `Product translation reopened N job(s) that had used all 5 attempts ...` —— 自动复位生效了，说明之前有一段时间在持续失败，要回头查原因。

## 验证与回退

后端执行 `scripts/test-goods-inventory.ps1`，涵盖公开字段范围、缓存复用、编辑刷新、长文分块完整性、失败隔离、配额退还、队列优先级与字段顺序、终态跳过、基础设施退避、字符额度和接口响应解析，以及本次新增的**平台自营内容范围（商家投稿与未发布内容查不到）、author/location 不计费、内容字段顺序、哈希前缀隔离、两类资源各自的扫描游标**。前端执行 `npm run verify` 和 `npm run verify:mp-weixin`。

内容管线的接口验证（`ids` 用真实的 `auc_content.content_id`）：

```
# 平台自营且已发布 —— 应返回 1 条 entry，source 里只有 title/summary/content 三个键
curl -s 'https://paimais.oksja.cn/app/content/translations?ids=1'

# 商家投稿的文章 / 未发布的草稿 —— 应返回 "entries":[]
curl -s 'https://paimais.oksja.cn/app/content/translations?ids=<商家投稿的contentId>'

# 对照：字段名与结构和商品接口逐字对齐，只有 goodsId/contentId 不同
curl -s 'https://paimais.oksja.cn/app/goods/translations?ids=14'
```

挑测试数据的 SQL：

```sql
SELECT content_id, content_type, status, submitter_user_id IS NULL AS platform_owned, LEFT(title,20)
FROM auc_content ORDER BY content_id DESC LIMIT 20;
```

`platform_owned=1 AND status='published'` 的那几条应该有译文，其余应该返回 0 条 entry。

上线前建议再做一次故障演练：用一个错的 API Key 启动，观察日志出现带 HTTP 状态码的 message、`auc_translation_usage.source_characters` 不增长、`auc_goods_translation.attempts` 不增长；改回正确密钥后 15 分钟内自动恢复，无需手工 SQL。

隔离 QA 已验证商家实际提交商品、审核前不可查、审核后译文查询、英文首页和详情、切回中文、编辑失效、隐藏商品排除；译文由测试数据预置，尚未验证真实腾讯云鉴权或翻译质量。

暂停调用可将开关设为 `false` 并重启；彻底回退功能时恢复部署前的后端 JAR 和 H5 入口。新增表和新增列可以保留，避免删除缓存——`priority`、`seq` 两列和 `skipped` 状态对旧版本 JAR 无害，旧代码只是不读它们。内容译文只是 `auc_goods_translation` 里多出来的若干 `source_hash` 行，因为前缀不同，商品侧的代码永远算不出这些 key，回退后既读不到也不受影响。`auc_content` 上新增的 `idx_auc_content_translation` 索引同理，删不删都可以。本次没有改写原商品或内容字段，不需要反向修改商品、内容、订单或资金记录。

**这次调整了接口契约（新增 `/app/content/translations`、`GoodsTranslationText` 的字段白名单按资源类型参数化），但商品翻译功能本身从未在生产部署过，所以不存在线上兼容负担。** 已有的商品哈希（`goods-en-v1` 前缀）逐字节未变，即使某个环境已经跑过一轮回填，缓存也不会作废。
