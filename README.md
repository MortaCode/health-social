# 高并发健康社交平台 · 后端核心模块

> Spring Boot **4.1.1 GA**（Jakarta EE）+ **JDK 17** + Maven
> 覆盖五大核心模块：热点探测与多级缓存、亿级点赞削峰、推拉结合 Feed 流、分级限流与打赏最终一致性、**个性化推荐（多路召回 + 排序 + 打散）**。
>
> 其中 **推荐模块是后加的独立模块**：只新增 `modules.recommend` 包与 `db/rec_*.sql`，对既有代码的改动只有
> `ArticleService.publish()` 里的 **1 行事件发布**。详见 [3.5](#35-个性化推荐多路召回--排序--打散)。

---

## 〇、增量改造（v2.0）：从「分发底座」到「业务闭环」

> 改造主题：补齐真实健康社交平台赖以生存的**内容生产 → 合规审核 → 分发 → 互动 → 通知 → 治理**闭环。
> 三个新域独立成包、独立建表、独立 Redis 前缀，既有域只做最小接入。

| 新增域 | 解决的真实需求 | 关键能力 | 入口 |
|---|---|---|---|
| `modules.compliance` 内容合规 | 医疗内容监管红线；普通用户不得发布诊疗建议；违规必须可治理 | DFA 违禁词（104 词，抗空格/符号/全角/繁体/零宽变形）+ 联系方式正则 + 医生资质校验 + SimHash 近似查重；审核工单与状态机；阶梯处罚（警告→禁言1天→禁言7天）；下架三件套联动 | `/compliance/*` |
| `modules.comment` 评论互动 | 只有点赞没有讨论，社交链路断裂 | 两级评论（楼中楼）；**先发后审**；热度排序（互动分 × 时间衰减）；评论点赞 Lua + 定时回写；防重复提交 | `/comment/*` |
| `modules.notification` 通知中心 | 被点赞/评论/关注/审核结果无感知，创作者缺少正反馈 | 事件驱动 + MQ 异步；点赞聚合（"张三等 12 人赞了你的文章"）；未读数缓存缺失自动重建；幂等消费 | `/notification/*` |

**对既有代码的改动清单（全部可审计）**

| 文件 | 改动 |
|---|---|
| `modules/article/ArticleService.java` | 发布前接机审门禁；`detail` 读时过滤非正常状态；监听审核通过 / 下架事件；评论数用 Redis 权威计数覆盖 |
| `modules/article/ArticleController.java` | `publish` 返回 `PublishVO{article, auditStatus, message}`，区分"已发布 / 待审核" |
| `modules/like/LikeService.java` | 点赞状态变化且为"赞"时发布 `UserLikedEvent`（1 处） |
| `modules/feed/FollowController.java` | 新关注成功时发布 `UserFollowedEvent`（1 处） |
| `config/RabbitConfig.java` | 新增通知拓扑 `ex.notify / q.notify / ex.notify.dlx / q.notify.dlq` |
| `resources/application.yml` | 新增 `health.compliance.* / health.comment.* / health.notification.*` |
| `resources/mapper/recommend/RecArticleScanMapper.xml` | 兜底扫描加 `status = 1`，待审/驳回/下架内容不进候选池 |
| `common/GlobalExceptionHandler.java`（新增） | 业务异常统一返回 `Result`（429 / 4003 / 4030 可读化） |
| `modules/recommend/event/ArticleTakenDownListener.java`（新增） | 下架事件清理推荐索引（候选池 / 标签倒排 / 作者索引 / 相似表） |

**详细文档**

- [docs/项目架构说明书.md](docs/项目架构说明书.md) —— 分层架构、模块地图、运行时视图、数据架构、ADR、容错降级矩阵、容量与演进
- [docs/需求核心链路说明书.md](docs/需求核心链路说明书.md) —— 9 条核心链路的端到端时序、规则、状态、异常与验收要点（AC）

**改造后验证**：`mvn -o -DskipTests compile` / `package` 均 BUILD SUCCESS；`mvn -o test` 41 个用例全部通过；应用可正常启动（词库加载 104 词条）；`POST /compliance/precheck` 实测拦截与放行符合预期。

---

## 一、技术栈

| 组件 | 选型 | 说明 |
|---|---|---|
| 框架 | Spring Boot 4.1.1 (Jakarta EE 11) | Web / AOP / Scheduling |
| AOP | spring-boot-starter-**aspectj** | SB4 已移除 `spring-boot-starter-aop` |
| JSON | Jackson 2（`jackson-databind` + `jsr310`） | SB4 默认切到 Jackson 3，Jackson 2 需显式声明 |
| 缓存本地层 | Caffeine 3.2.4 | TTL 5 分钟，TinyLFU 淘汰 |
| 缓存分布层 | Redis（Lettuce，spring-boot-starter-data-redis） | 二级缓存 + 计数 + ZSet |
| 分布式工具 | Redisson 4.7.0 | 缓存重建分布式锁（single-flight） |
| 消息 | RabbitMQ（spring-boot-starter-amqp） | 点赞事件削峰、延迟重试、死信 |
| 数据库 | MySQL 8 + MyBatis-Plus 3.5.17 | 批量 upsert / 批量 update |
| 构建 | Maven | `mvn -DskipTests package` |

> ⚠️ **版本说明（重要，均为实测后调整）**
> 1. 提示词中的 `mybatis-plus-boot-starter` 与 Spring Boot 4 **二进制不兼容**
>    （其 POM 内部 import 的是 `spring-boot-dependencies:2.7.18`）。
>    改用 Baomidou 官方为 Spring Boot 4 发布的 **`mybatis-plus-spring-boot4-starter:3.5.17`**，
>    API 与用法完全一致（`@TableName` / `BaseMapper` / `LambdaQueryWrapper` 均不变）。
> 2. MP 3.5.9+ 将 `PaginationInnerInterceptor` 拆到 **`mybatis-plus-jsqlparser`** 模块，需显式引入。
> 3. Spring Boot 4 已**移除** `spring-boot-starter-aop`，改名为 `spring-boot-starter-aspectj`。
> 4. Spring Boot 4 默认使用 **Jackson 3**（`tools.jackson`），不再传递 `com.fasterxml.jackson`，
>    本项目显式引入 Jackson 2（`jackson-databind` + `jackson-datatype-jsr310`），
>    版本由 SB 的 `jackson-2-bom:2.21.5` 托管。
> 5. **不要加 `@EnableCaching`**：本项目手写多级缓存（Caffeine + Redis），
>    没有用 Spring Cache 抽象，因此不需要 `CacheManager` bean。
>    若误加 `@EnableCaching` 又没提供 `CacheManager`，启动会抛
>    `NoSuchBeanDefinitionException: No qualifying bean of type 'CacheManager'`。
> 6. **Spring AMQP 4.x 的 `Jackson2JsonMessageConverter` 信任包是「精确包名匹配」，不是前缀/通配**。
>    它先对类名取 `ClassUtils.getPackageName()`（如 `com.health.social.modules.like.event.LikeEvent` →
>    `com.health.social.modules.like.event`），再与信任列表做 `equals` 比较。因此
>    `setTrustedPackages("com.health.social.*")` **永远匹配不到子包类**，反序列化直接抛
>    `IllegalArgumentException: ... is not in the trusted packages`。
>    本项目用 `PrefixTrustedClassMapper`（覆写 public 的 `toJavaType`）做前缀匹配解决，
>    信任 `com.health.social` 整棵子树，对新增消息包天然兼容。

**编译状态：`mvn -B -DskipTests package` → BUILD SUCCESS**（JDK 17.0.11 / Maven 3.9.8）

---

## 二、快速开始

```bash
# 1. 初始化数据库（既有四大模块）
mysql -uroot -p < src/main/resources/db/schema.sql

# 1.1 推荐模块的独立表（只新增，不改动上面的表）
mysql -uroot -p < src/main/resources/db/rec_schema.sql

# 1.2 可选：推荐模块演示数据（8 个标签 + 15 篇健康科普文章 + 兴趣画像）
#     没有内容的话推荐链路会返回空页，建议本地联调时执行
mysql -uroot -p < src/main/resources/db/rec_demo_data.sql

# 1.3 增量改造：内容合规 / 评论 / 通知 三张业务域的表（只新增表 + 扩展 t_article.status 语义）
mysql -uroot -p < src/main/resources/db/increment_schema.sql

# 2. 修改配置
#    src/main/resources/application.yml 中的 MySQL / Redis / RabbitMQ 地址

# 3. 编译 & 启动
mvn -DskipTests package
java -jar target/health-social.jar
```

> **首次启动推荐模块**：候选池是靠"文章发布事件 + 定时兜底扫描"填充的。
> 如果是给已有数据的库上线，先调一次 `POST /recommend/pool/backfill?limit=500`
> 把存量文章灌进候选池，或等 2 分钟让兜底扫描自动补齐。

### 接口速览

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/article/{id}` | 文章详情（挂 `@HotDetect` + `@RateLimit`） |
| POST | `/article` | 发布文章（触发 Feed 推/拉） |
| POST | `/like/{articleId}?op=1` | 点赞 / 取消（`op=0` 取消） |
| GET | `/like/count/{articleId}` | 点赞数（读 Redis，实时） |
| GET | `/feed?cursor=&size=20` | 首页时间线（推拉归并） |
| POST | `/follow/{id}` / DELETE | 关注 / 取关 |
| POST | `/donate` | 公益打赏（本地事务表） |
| GET | `/recommend?cursor=&size=20&scene=home` | **个性化推荐流**（多路召回 + 排序 + 打散） |
| POST | `/recommend/feedback` | **推荐反馈**（`CLICK` / `LIKE` / `DISLIKE`），驱动兴趣画像与相似召回 |
| GET | `/recommend/debug/{articleId}` | 单篇文章的推荐特征解释（标签 / 相似文章 / 实时计数 / 权重） |
| GET | `/recommend/stats` | 推荐模块运行状态（召回通道、候选池、水位线、缓冲积压） |
| POST | `/recommend/sim/rebuild` | 手动触发相似度重建 |
| POST | `/recommend/pool/backfill?limit=500` | 手动把存量文章灌入候选池 |
| POST | `/cache/warmup?topN=100` | **缓存预热接口** |
| GET | `/cache/stats` | 各级缓存命中率、刷盘批次 |
| GET | `/cache/hot?topN=100` | HeavyKeeper 热点榜 |
| POST | `/cache/like/flush` | 手动触发点赞刷盘 |
| POST | `/compliance/precheck` | **发布前内容预检**（不落库，返回风险等级与命中词） |
| GET | `/compliance/audit/tasks` | **待人工审核工单**（审核员） |
| POST | `/compliance/audit/{taskId}/approve` | **人工审核通过**（审核员） |
| POST | `/compliance/audit/{taskId}/reject` | **人工审核驳回**（审核员） |
| POST | `/compliance/article/{articleId}/takedown` | **下架文章**（审核员） |
| POST | `/compliance/comment/{commentId}/takedown` | **下架评论**（审核员） |
| GET | `/compliance/violations?userId=&limit=` | **违规记录**（审核员） |
| GET | `/compliance/stats` | **合规运行状态**：今日机审分布 / 待审量 / 词库规模 |
| GET | `/compliance/punishment/{userId}` | **用户是否禁言中**（审核员） |
| POST | `/comment` | **发表评论 / 回复**（`parentId` 非空即回复） |
| GET | `/comment/list?articleId=&sort=hot\|new&page=&size=` | **评论列表**（一级评论分页 + 楼中楼预览 + 是否已赞） |
| POST | `/comment/{commentId}/like?op=1` | **评论点赞 / 取消**（`op=0` 取消） |
| DELETE | `/comment/{commentId}` | **删除自己的评论** |
| GET | `/notification/list?cursor=&size=` | **通知收件箱**（游标分页） |
| GET | `/notification/unread` | **未读数**（总数 + 分类型） |
| POST | `/notification/read/{id}` | **单条已读** |
| POST | `/notification/read-all` | **全部已读** |

调试用请求头：`X-User-Id`（默认 20001）、`X-User-Level`（0 普通 / 1 认证医生 / 2 明星医生；演示环境同时用 2 代表运营审核员）。
审核相关接口需携带 `X-User-Level: 2`，否则返回 `code=403`。

---

## 三、模块详解

### 3.1 热点探测与多级缓存

```
请求 → @RateLimit（限流）→ @HotDetect（旁路统计）
                                  │
                                  ▼
                Caffeine L1（TTL 5min，命中率目标 ≥85%）
                                  │ miss
                                  ▼
                         Redis L2（TTL 10min + 抖动）
                                  │ miss
                                  ▼
                Redisson 分布式锁（single-flight）→ MySQL
```

**HeavyKeeper 热点探测** `infra/cache/HeavyKeeperDetector.java` + `lua/heavy_keeper.lua`

- 结构：Redis Hash 存桶数组（`count * 2^32 + fingerprint`），Redis ZSet 存 TopK 榜单；
  两个 key 使用相同 hash tag `{article}`，Cluster 下同 slot，一段 Lua 原子完成。
- 算法：命中 → `count+1`；冲突 → 以概率 `1/2^count` 衰减，衰减到 0 则抢占该桶。
- 与 Count-Min Sketch / PFCOUNT 的差异（见类注释）：
  - PFCOUNT 只能算基数，给不出单对象的频次；
  - Count-Min 只增不减，冷数据长期霸榜，新热点挤不进来；
  - HeavyKeeper 指数衰减让"大象流"快速登顶，d=4 / w=100000 约 3.2MB 即可高精度识别 Top100。
- 切面 `HotArticleDetectAspect`：SpEL 从方法参数提取 ID，**异步**上报（线程池打满才回落到主线程），
  支持 `health.hot.sample-rate` 采样；任何异常都降级，绝不拖垮主链路。

**CacheService 多级缓存** `infra/cache/CacheService.java`

本地命中率 85% 的四层保障：

1. 回源即回填 L1，热点数据天然常驻；
2. Caffeine **TinyLFU** 淘汰策略，高频条目几乎不会被冷数据挤掉；
3. **主动保活**：`CacheWarmupService` 每 30s 拉取 HeavyKeeper TopN，对榜单内 key 提前重建（refreshAhead），
   让热点 TTL 永不真正到期 —— 这是把理论命中率推到 85%+ 的关键，也消除了"热点同时过期 → Redis 雪崩"；
4. **预热接口**：`POST /cache/warmup` 灌满 L1 + L2，并通过 Redis Pub/Sub 广播让集群所有节点一起预热。

一致性：更新走 Cache-Aside（先删 Redis，再 Pub/Sub 广播清各节点本地缓存），
最坏不一致窗口 = L1 TTL（5 分钟）。缓存穿透用空值标记（TTL 120s）防御。

### 3.2 原子点赞与异步削峰

```
客户端 → LikeService.toggle()
            │  Lua（原子）
            ├─ SADD user:like:set:{uid}      幂等判重（返回 0 = 重复操作，直接丢弃）
            ├─ INCRBY article:like:count:{aid}
            └─ SADD article:like:users:{aid}
            │  仅 changed==1 才投递
            ▼
         RabbitMQ ex.like → q.like.write
            │
            ▼
        LikeConsumer：入内存聚合缓冲（O(1) 返回，立即 ACK）
            │  每 500 条 或 每 5 秒
            ▼
        batchUpsert(500 条) + batchIncrLikeCount(去重后 N 条)
```

**为什么必须 Lua**：`SISMEMBER` + `INCR` 是 check-then-act，拆开一定重复计数；
`MULTI/EXEC` 没有 if-else 能力。Lua 在 Redis 单线程原子执行是唯一正解。

**削峰三步**（`modules/like/LikeAggregator.java`）：

- 关系聚合：`(userId, articleId) → 最新状态`，窗口内反复点赞/取消只留 1 条 upsert；
- 计数聚合：`articleId → Σdelta`，+1/-1 在窗口内**自然抵消**（"先赞后取消"净增为 0）；
- 批量刷盘：500 条一批、一次网络往返，配合 `rewriteBatchedStatements=true`，
  相比"一消息一写"DB 写入 TPS 下降 **80%+**。

**可靠性**（`config/RabbitConfig.java`）：

| 场景 | 处理 |
|---|---|
| 入缓冲成功 | `basicAck` |
| 消息处理异常 | `basicNack(requeue=false)` → 队列 DLX `ex.like.retry` → **10s TTL 延迟队列** → 自动回投主队列 |
| 重试 ≥ 3 次（读 `x-death.count`） | 转发 `ex.like.dlx` → `q.like.dlq` **死信队列** |
| 刷盘失败 | 数据**回滚回缓冲区**后 ACK，避免 redelivery 重复计数 |
| 生产者侧 | Publisher Confirm + Returns 回调 |

不用 `spring.rabbitmq.listener.simple.retry`：那是线程内 sleep 重投，会阻塞消费者、打满 prefetch、把消息钉在单节点。

**防漂移**：每小时 `syncLikeCountFromRedis` 以 Redis 计数（权威）全量回写 DB，把误差收敛到 0。

### 3.3 推拉结合 Feed 流

| 作者类型 | 写路径 | 读路径 |
|---|---|---|
| 普通用户（粉丝 < 5w） | 发件箱 + **异步扇出**到粉丝收件箱 | 只读收件箱 |
| 大 V / 明星医生（≥ 5w） | 只写**时间分桶**发件箱 | 读时**拉取**大 V 分片并归并 |

**BigKeySplitter** `modules/feed/BigKeySplitter.java`

明星医生 350w 粉丝、数万条帖子塞进一个 ZSet 会造成：单 key 数十 MB、AOF/RDB 卡顿、Cluster 热点 slot。
方案是按时间分桶：

```
feed:outbox:shard:{authorId}:{bucketIndex}   每桶 6 小时
feed:outbox:meta:{authorId}                  桶索引（ZRANGEBYSCORE 裁剪时间范围）
```

- 分片 key **不带 hash tag**，CRC16 自然把不同桶散到不同 slot，消除热点；
- 读时从最新桶往回扫，凑够 limit 即停，历史桶可整体 TTL 或转冷存。

**FeedMergeService** `modules/feed/FeedMergeService.java`

- k 路归并（最小堆），每路内部已按 score 降序，复杂度 O(N log k)；
- 每路最多取 `pageSize` 条，N 被限制在 `pageSize × (k+1)`，不随大 V 发帖量爆炸；
- 复合游标 `score:articleId` —— 只用时间戳会漏掉同毫秒发布的两条动态；
- 输出严格按 score 降序，去重后截断。

### 3.4 分级限流与打赏对账

**UserRateLimiter** `infra/ratelimit/UserRateLimiter.java` + `lua/token_bucket.lua`

- 令牌桶（恒定速率补充 + 桶容量控突发），优于固定窗口（临界突刺 2 倍）与滑动窗口（存储成本）；
- 阈值差异化：`普通 20/s · 容量 40` / `认证医生 100/s · 容量 200`；
- 惰性填充（按时间差算令牌），一次 Lua 原子完成"补 + 扣"；
- Redis 抖动 **fail-open**（保护层不能反过来搞垮全站），切面 `@Order(1)` 让被限流请求不污染热点统计。

**DonateService** `modules/donate/DonateService.java` —— 本地事务表最终一致性

```
BEGIN
  1. UPDATE t_user_wallet SET balance=balance-x WHERE user_id=? AND balance>=x   （条件扣款）
  2. INSERT t_donate_record       (INIT)       ← 业务数据
  3. INSERT t_donate_local_record (PENDING)    ← 待办消息，与业务同事务
COMMIT
afterCommit → 4. 调基金会（bizNo 幂等，指数退避 1/2/4/8…≤30min，最多 5 次）
              5. 成功：local=SUCCESS，业务单=CONFIRMED
                 终态失败：local=DEAD + 冲正退款 + 业务单=CLOSED
T+1 02:30  → 6. 与基金会日账单对账，兜底所有"沉默的不一致"
```

- 幂等：`t_donate_record.uk_biz_no` 唯一索引，重复提交只扣一次；
- 定时任务 `retryPendingRecords`（60s）扫描 `PENDING/SENT` 重投，实现"至少一次"；
- **T+1 日终对账** `DonateReconcileJob.reconcileDaily()`：双向比对
  （本地有远端无 `MISSING_REMOTE` / 远端有本地无 `MISSING_LOCAL` / 金额不一致 `AMOUNT_DIFF`），
  结果落 `t_reconcile_report`，差异项打 ERROR 日志并预留告警接入点。
- 对比 MQ 事务消息：本地事务表不依赖半消息能力，实现简单、可观测性更好，打赏是低频写，代价可接受。

### 3.5 个性化推荐（多路召回 + 排序 + 打散）

> 本模块是**后加的独立模块**。设计约束是"新开一个模块，不要过度修改推流模块"，
> 因此它在包、表、Redis key、线程、接口五个层面都与推流模块隔离，
> 对既有代码的改动只有 1 行。

#### 与推流模块的边界

| 维度 | 推流模块（Feed 流） | 推荐模块（Recommend） |
|---|---|---|
| 包 | `com.health.social.modules.feed` | `com.health.social.modules.recommend` |
| 接口 | `GET /feed` | `GET /recommend` |
| 数据驱动 | **社交图谱**（我关注了谁） | **兴趣图谱 + 热度 + 内容相似** |
| 排序依据 | 发布时间倒序 | 7 特征加权（含个性化） |
| Redis 前缀 | `feed:*` | `rec:*` |
| 表 | `t_article` / `t_user_follow` / `t_profile` | 只**新增** `t_tag` / `t_article_tag` / `t_user_interest` / `t_rec_exposure` / `t_rec_feedback` |
| 对既有代码的改动 | —— | **仅 `ArticleService.publish()` 新增 1 行 `publishEvent`** |

推荐模块对推流模块的复用方式是**只读**：
`FollowRecallChannel` 注入 `FollowService` 判断大 V、注入 `BigKeySplitter.range()` 读大 V 时间分桶，
读的是**同一份** `feed:outbox:*` 存储（保证"Feed 里能看到的内容，推荐里也能看到"），
但**不写入、不修改**推流模块的任何逻辑。

#### 链路

```
GET /recommend
      │  ① 用户侧特征一次性加载（关注列表 / 兴趣画像 / 最近点赞）—— 多路共享，避免重复 IO
      ▼
 ┌───────────────────────── ② 多路召回（5 路，各自容错） ─────────────────────────┐
 │  hot      热点召回    HeavyKeeper TopN（只读复用推流模块已统计好的 hk:top:{hot}） │
 │  follow   关注召回    只读 feed:outbox / 大V分片，作者轮转避免被单个大V刷屏        │
 │  interest 兴趣召回    rec:interest:{uid} → rec:tag:articles:{tagId} 倒排索引     │
 │  sim      相似召回    rec:like:recent:{uid} → rec:sim:{aid}（Item-CF + 标签Jaccard）│
 │  fresh    新鲜度召回  rec:cand:fresh（新内容扶持，破除马太效应）                  │
 └────────────────────────────────┬─────────────────────────────────────────────┘
                                  │  Map 去重 + 通道置信度（多路命中加权）
                                  ▼
                        ③ 富化（批量，禁止 N+1）
                           文章本体 / 标签 / 作者等级 / 实时曝光点击计数（MGET）
                                  ▼
                        ④ 过滤
                           已曝光（在线去重）/ 自己发的 / 已点赞 / 已删除
                                  ▼
                        ⑤ 排序（Ranker，7 特征线性加权 + 负反馈乘性惩罚）
                                  ▼
                        ⑥ 打散（Diversifier，作者/标签约束，三阶段贪心保证填满）
                                  ▼
                        ⑦ 回填 VO + 曝光上报（Redis 去重 + 异步批量落库）
```

#### 多路召回

| 通道 | 数据源 | 作用 | 冷启动表现 |
|---|---|---|---|
| `hot` | `hk:top:{hot}`（推流模块已在统计） | 全站热度，覆盖"内容质量"信号 | ✅ 始终可用 |
| `follow` | `feed:outbox:*` / `feed:outbox:shard:*`（只读） | 社交关系，解决"我在意的人发了什么" | ✅ 有基础关注即可 |
| `interest` | `rec:interest:{uid}` + `rec:tag:articles:{tagId}` | 个性化主力，解决"我关心什么" | ❌ 无画像时空掉 |
| `sim` | `rec:like:recent:{uid}` + `rec:sim:{aid}` | 行为相似，解决"和我口味相近的人在看什么" | ❌ 无行为时空掉 |
| `fresh` | `rec:cand:fresh` | 新内容扶持 + 全链路兜底 | ✅ 始终可用 |

设计要点：

- **通道必须自愈**。每个通道内部 `try/catch` 吞异常并降级为空，编排层再兜一层。
  一路召回挂掉只损失覆盖率，绝不能让整页推荐失败 —— 召回是"多多益善"，不是"全有或全无"。
- **多路共识加分**。同一篇文章被多路命中时，`Candidate.channelScore()` 用
  `0.6*max + 0.4*min(1,Σ)` 计算置信度：既不让"被一个高置信通道强命中"吃亏，
  又奖励"多路同时看中"的内容。
- **必须有 fresh 通道**。只靠热点 + 兴趣 + 相似会形成马太效应：新内容没有历史数据，
  永远进不了热榜也匹配不上画像，于是永远没有曝光机会，内容生态会快速板结。
- **接口化可插拔**。新增一路召回 = 新增一个 `RecallChannel` 实现类，编排/排序/打散零改动。

#### 排序（`Ranker`）

显式加权线性模型，不是深度模型 —— 因为推荐结果要能回答"为什么推给我"，线性权重天然可归因
（`GET /recommend/debug/{articleId}` 会把每个特征的归一化值和最终分摊开）。

| 特征 | 计算 | 为什么这样算 |
|---|---|---|
| `hot` | `h=ln(1+imp+5·clk)`，再 `h/(1+h)` | 对数压制头部（10 万曝光不该是 1 万的 10 倍收益）；点击权重 ×5，因为点击比曝光珍贵 |
| `quality` | 点赞率的 **Wilson 下界**（95%） | 直接算 `likes/imp` 会让"1 曝光 1 赞"的偶然样本（100%）压过"1 万曝光 3000 赞"的优质内容；Wilson 下界对样本量做置信惩罚，样本越少越保守 |
| `fresh` | `0.5^(age/halfLife)` | **半衰期**语义（24h 衰减到一半）。注意别写成 `exp(-age/halfLife)`，那样 24h 后是 `1/e≈0.368`，衰减比预期快得多 |
| `interest` | 文章标签与兴趣画像的饱和累加 `1-e^(-Σ)` | 命中标签越多分越高但收敛到 1，避免"堆标签"的内容无限得分 |
| `follow` | 0 / 1 | 权重刻意只有 0.06：推荐流不是关注流，关注权重过大就退化成推流模块的时间线，失去探索价值 |
| `author` | 明星医生 1.0 / 认证 0.6 / 普通 0.25 | 医疗内容对可信度极敏感，权威作者应获得稳定加成 |
| `channel` | 召回通道置信度 | 多路共识 |

**负反馈是乘性的**：`1/(1+dislikes)` —— 1 次不感兴趣砍半，2 次降到 1/3。
乘性惩罚的语义是"这条内容对我无效"，比线性减分更符合直觉，且保证无论其它特征多高都排不到前面。

**冷启动单独一档权重**：新用户既没有兴趣画像也没有点赞行为，如果沿用老用户权重，
`interest` 项恒为 0 等于白占 14% 的权重预算。冷启动档把 `interest` 归零，
权重让给 `hot`(0.38) 与 `fresh`(0.28)，并整体提升"不依赖个人行为"的特征占比。

#### 打散（`Diversifier`）

纯按分数取 TopN 会出现"一个明星医生的 5 篇高血压科普霸屏前 5 条"。
三阶段贪心解决，且**保证一定填满**：

```
Phase A  硬约束：同作者 ≤ maxPerAuthor、同标签 ≤ maxPerTag、且不与上一条同作者
Phase B  放宽相邻：允许相邻同作者，数量约束仍生效
Phase C  兜底补齐：按分数顺序把剩余候选填满
```

阶段化而不是一次性加约束，是因为"约束太紧导致选不满"比"多样性差"更糟：
用户要滑到底才能触发下一页。宁可放宽多样性，也不能给半页 —— 这是工业界的通行取舍。

#### 曝光去重与分页语义（重要）

推荐流是"每次请求重新算一遍"，算法又是确定性的：不做处理的话，用户下拉刷新 10 次会看到同一批内容 10 次。
本模块用**曝光集合当分页状态**：

- 每次返回的条目立即写入 `rec:exposed:{userId}`（ZSet，score=曝光时间）；
- 下次请求时这些条目被过滤掉，于是自然返回"没看过的新内容"；
- `cursor` 只用于客户端记录已消费数量，服务端**不做 offset 跳过**（推荐流的 Top20 每次都不一样，offset 毫无意义）。

用 ZSet 而不是 Set 是为了**滑动窗口**：只记住最近 `exposure-window-size`(2000) 条，
被挤出窗口的内容自然重新进入候选 —— 好内容过一段时间重看仍有价值，不该"看一次就永久消失"。

#### 反馈闭环

| 动作 | 系统动作 |
|---|---|
| `CLICK` | 点击计数 +1；文章标签兴趣分 +0.3 |
| `LIKE` | 点击计数 +1；兴趣分 +1.0；**写入共现矩阵**（`rec:sim` 实时 ZINCRBY） |
| `DISLIKE` | 不感兴趣计数 +1；兴趣分 −2.0；写入"近期不再推荐"集合（硬过滤） |

四类数据同时落两处：Redis（在线立刻生效）+ `t_rec_exposure` / `t_rec_feedback`（离线训练与效果归因）。
反馈入口复用既有的 `@RateLimit` 令牌桶，但用独立的 `api` 标识，配额与 Feed 接口互不挤占。

#### 数据供给：实时事件 + 兜底扫描

```
文章发布 ──┬─ ArticleService.publish() 发 Spring 事件（1 行）
           │        └→ @EventListener 立刻写候选池 + 标签倒排
           │
           └─ @Scheduled 每 2 分钟按 (create_time, id) 水位线增量扫描 t_article（兜底）
                    └→ 事件丢失 / 服务重启期间的发布 / 历史存量数据，最终都会被补齐
```

- **兜底扫描是"推荐模块可独立部署"的关键**：即使删掉那一行事件发布，候选池仍会被扫描维护起来，
  只是新内容上线延迟从毫秒级变成分钟级。
- 所有索引写操作都是 `ZADD`（幂等），所以两条通路可以放心重复处理同一篇文章。
- 水位线用 `(create_time, id)` **双键游标**：`create_time` 是秒精度且文章常批量发布，
  只用时间做游标会漏（用 `>` 漏掉同秒剩余）或死循环（用 `>=` 反复扫同一批）。
- 多实例用 Redisson 锁选主，且**刻意不传 leaseTime** 以启用 watchdog 自动续期
  （传固定租约的话，任务超时后锁提前释放，另一个节点会重复执行整批扫描）。

#### 独立表结构（`db/rec_schema.sql`）

| 表 | 用途 |
|---|---|
| `t_tag` | 标签字典 |
| `t_article_tag` | 文章标签（内容侧特征，**旁挂**，不往 `t_article` 加字段） |
| `t_user_interest` | 兴趣画像持久化副本（在线读写走 Redis，本表由定时任务回写，用于恢复与离线分析） |
| `t_rec_exposure` | 曝光流水（离线训练样本） |
| `t_rec_feedback` | 反馈流水（正负样本） |

演示数据见 `db/rec_demo_data.sql`（8 个标签 + 15 篇健康科普文章 + 标签关联 + 2 个用户兴趣画像）。

#### 并发与一致性细节

- **兴趣分加减必须用 Lua**（`lua/rec_interest.lua`）：`读 → 加减 → 裁剪到 [0,cap] → 决定 HSET/HDEL → 续期`
  是 check-then-act，拆成多条命令在"用户并发点击 + 定时衰减"同时发生时会丢失更新、
  或把分数减成负数。单 key 操作，无需 hash tag。
- **批量点赞判断用 `executePipelined`**：800 条候选逐个 `SISMEMBER` 就是 800 次 RTT，会把 P99 拉爆。
- **实时计数用 `MGET`**：曝光/点击/不感兴趣 3 次 MGET 拿回全部候选的计数。
- **曝光/反馈异步批量落库**：内存队列 + 5 秒刷盘，队列满了**直接丢弃**而不是打爆内存 ——
  这是明确取舍：曝光是离线样本，丢几条不影响线上，但绝不能因为离线数据把线上服务搞挂。
- **分层容错**：召回通道 = 尽力而为（挂了只少一路）；文章富化 = 硬依赖（拿不到就没内容可推，快速失败）；
  标签/作者等级 = 打分依赖（失败降级为 0，不影响内容展示）。

### 3.6 内容合规审核（`modules.compliance`，增量改造）

> 健康内容的监管红线：不得承诺疗效、不得宣传处方药、非医师不得开展诊疗建议。本模块把"发布"从
> "写库即上线"改造成 **机审三级 → 人审工单 → 发布/驳回 → 下架治理** 的闭环。

**机审流水线**（`ContentRiskAnalyzer` + `SensitiveWordFilter` + `SimHash`）

```
标题 + 正文
  ├─ 长度校验（> 20000 字 → BLOCK）
  ├─ 归一化：NFKC → 小写 → 繁转简 → 只留字母数字汉字（对抗"根 治 / 根*治 / 全角 / 繁体 / 零宽字符"）
  ├─ DFA 违禁词（dict/medical-forbidden.txt，104 词，6 类）
  │    · BLOCK 词（违法违规 / 明确导流）→ 一票否决
  │    · REVIEW 词 → 每条 +10 分
  │    · PRESCRIPTION 类：认证医生跳过；普通用户命中 → +10 且标注"非认证医生"
  ├─ 联系方式正则（手机号 / 微信号 / QQ / 外链）→ 每条 +25 分，类别 TRAFFIC
  ├─ SimHash 查重（Redis 最近 500 条指纹，汉明距离 ≤ 10）→ 叠加 REVIEW
  └─ 汇总：score ≥ 50 或 BLOCK 词 → BLOCK；score ≥ 1 → REVIEW；否则 PASS
```

- **为什么用 DFA**：逐词 `contains` 是 N 次全串扫描，正则回溯不可控；DFA 一次扫描 `O(文本长度 × 最大词长)`，与词库规模无关，且编译后只读天然线程安全。
- **为什么三级而不是两级**：医疗科普天然会出现"治愈率""副作用"，命中即拒会大量误杀；把"不确定"收敛到 REVIEW 交给人审，是真实内容安全体系的通行做法。多条 REVIEW 词叠加可跨过 50 分阈值直接拦截（累犯从重）。
- **资质校验以服务端档案为准**：`AuditService.resolveAuthorLevel` 读 `t_user_profile.level`，不信任客户端 `X-User-Level`（否则伪造医生身份即可绕过）。
- **SimHash 而非 MD5**：搬运者改一个标点 MD5 就变；64 位指纹对局部改写不敏感（实测近似重复距离约 8、无关文本 23+，阈值取 10）。

**审核状态机与发布门禁**（`ArticleService.publish` + `AuditService`）

```
publish()
  ├─ 禁言门禁（PunishmentService.assertNotMuted）
  ├─ 机审 BLOCK  → recordBlocked（REQUIRES_NEW 独立提交，不随回滚）+ 抛 BizException(4003)
  ├─ 机审 REVIEW → 文章 status=2（待审，不写缓存/Feed/推荐）+ 同一事务写 t_audit_task(PENDING)
  └─ 机审 PASS   → 文章 status=1 → distribute()：写缓存 + Feed + 推荐事件

人工 approve：工单条件更新 PENDING→APPROVED、文章 2→1 → 发布 ArticleApprovedEvent
              → ArticleService.onApproved（AFTER_COMMIT）执行 distribute()
人工 reject ：工单 → REJECTED、文章 2→3 → 写违规 + 阶梯处罚 + 通知作者
```

- 工单与文章状态全部用**条件更新**（`WHERE status='PENDING'` / `WHERE status=2`）抢占，两个审核员同时裁决只有一个成功。
- `REQUIRES_NEW` 的意义：发布拦截后抛异常回滚，若共用事务违规记录会一起被回滚，违规用户等于"白嫖"一次。
- 审核通过后的发布用 `@TransactionalEventListener(AFTER_COMMIT)`，避免"事务回滚但内容已进 Feed"。

**阶梯处罚**（`PunishmentService`）

| 近 30 天违规次数 | 动作 | 效果 |
|---|---|---|
| 1 | WARN | 仅留痕 |
| 2 | MUTE_1D | 禁言 1 天（`t_user_punishment` + Redis `compliance:mute:{uid}` TTL） |
| ≥3 | MUTE_7D | 禁言 7 天 |
| 运营下架 | TAKEDOWN | 只留痕不处罚 |

**下架三件套**：`t_article.status=0` + 删除文章缓存并广播各节点清 L1 + 发布 `ArticleTakenDownEvent`（推荐侧移除候选池 / 标签倒排 / 作者索引 / 相似表）。Feed 与推荐的读路径统一经 `ArticleService.detail` 过滤 `status != 1`，因此下架秒级全链路不可见，且无需回扫百万级收件箱。

### 3.7 评论互动（`modules.comment`，增量改造）

- **两级结构**：`rootId=0` 为一级评论；回复的回复仍挂到同一个一级评论（`rootId` 指向一级评论，`parentId` 指向直接父评论，`replyToUserId` 用于"回复 @某人"），层级永不超过两级。
- **先发后审**：文章是"先审后发"，评论是"先发后审"—— BLOCK（违法违规/明确导流）直接拒绝并记违规；REVIEW 先展示并打标 `risk_level=REVIEW`，靠巡检/举报/运营下架兜底。评论区量大、单条价值低，逐条人审的延迟与成本都不可接受。
- **热度排序**（`CommentRanker`）：

```
engagement = 2 × 点赞 + 3 × 回复            // 愿意打字回复的互动更深
decay      = 0.5 ^ (ageHours / 72h)          // 半衰期 72 小时
hot        = (1 + ln(1 + engagement)) × decay
```

  SQL 先按 `(like_count*2 + reply_count*3)` 降序分页（对齐 `idx_article_hot`），再对当前页做时间衰减二次排序。没有衰减的话三年前的"神评"会永久霸占第一条，评论区会板结。
- **防刷**：同用户同内容 60 秒 `SETNX` 去重；禁言用户不可评论；待审/下架文章不可评论。
- **计数一致性**：文章评论数 Redis `comment:count:{articleId}` 为读路径权威（`ArticleService.detail` 覆盖 DB 快照），发布时"先载入再 +1，DB 异常补偿 DECR"；评论点赞走 `comment_like.lua` 原子维护 + `comment:like:dirty` 集合每 60 秒批量绝对覆盖回写 `t_comment.like_count`。
- **为什么评论不走 MQ 削峰**：评论 QPS 比点赞低两个数量级且每条要审核、要通知，同步落库换"发布即一致"更划算；点赞数回写才做异步。这是按量级做取舍，不是所有写路径都套同一套削峰。

### 3.8 通知中心（`modules.notification`，增量改造）

```
业务事件（Spring Event，@Async）                 MQ                         落库与聚合
UserLikedEvent    ─┐
UserFollowedEvent ─┼─► NotificationListener ─► NotifyEvent ─► q.notify ─► NotificationService.handle
CommentPublished  ─┘   （找接收者/渲染文案/拼 aggKey）          │            ├─ eventId 去重（SETNX 10min）
审核结果（合规域直投）                                          │            ├─ LIKE：notify_agg.lua 原子聚合
                                                              └─ 失败进 DLQ  └─ 其他：逐条 INSERT + 未读数 +1
```

- **点赞聚合**：同一 `(receiver, articleId)` 在 30 分钟窗口内合并为一条通知（"张三等 12 人赞了你的文章《…》"）。"取 nid → 首次分配 → 计数 → 记录触发者"必须原子：通知 ID 由调用方预生成雪花 ID，`notify_agg.lua` 内一次完成 HGET/HSET/HINCRBY/LPUSH/LTRIM，并发点赞不会各插一条。
- **未读数**：Redis Hash `notif:unread:{uid}`（field=类型）。**缓存不存在时从 DB `GROUP BY type` 重建**，而不是 `INCRBY 1` —— 否则会丢掉历史未读；Redis 重启/过期都能自愈。
- **幂等**：消费端 `eventId` 去重；已读用条件更新 `WHERE read_status=0`，重复调用不把未读扣成负数。
- **不拖慢主链路**：点赞/评论/关注接口只发进程内事件（`@Async`），通知落库走 MQ；MQ 不可用时降级为本地同步处理；通知失败绝不影响业务结果。
- **自己触发不通知**；回复同时是"对文章的评论"时只发 REPLY，不给作者重复发 COMMENT。

---

## 四、目录结构与模块划分

**组织原则：按功能（业务域）垂直切分，而不是按 controller / service / mapper / entity 技术分层横切。**

- 每个业务模块自成一个包，模块内部自带 Controller、Service、Mapper、Entity 与对外事件；
- 不再存在全局的 `controller` / `service` / `mapper` / `entity` 分层目录；
- `infra` 只放与业务无关的技术能力（缓存 / 限流），只被业务模块依赖，不反向依赖业务；
- 跨模块联动只允许依赖对方的**公开类**或 **Spring Event / MQ 消息**，禁止直接调用其它模块的 Mapper 做写入；
- Mapper 接口分散在各模块包内，统一用 `@Mapper` 注解 + `@MapperScan(basePackages = "com.health.social", annotationClass = Mapper.class)` 扫描。

```
health-social/
├── pom.xml
├── 提示词记录.md
├── README.md
└── src/main/
    ├── java/com/health/social/
    │   ├── HealthSocialApplication.java
    │   ├── common/                 公共内核（与业务无关）
    │   │   └── Result / RedisKeys / UserLevel / UserContext / BizException / GlobalExceptionHandler
    │   ├── config/                 全局技术配置
    │   │   └── Redis / Cache / Rabbit / ThreadPool / Web / PrefixTrustedClassMapper
    │   ├── infra/                  技术基础设施（不含业务语义）
    │   │   ├── cache/              HeavyKeeperDetector / HotDetect / HotArticleDetectAspect
    │   │   │                       CacheService / CacheInvalidationListener
    │   │   └── ratelimit/          UserRateLimiter / RateLimit / RateLimitAspect
    │   └── modules/                业务功能模块（模块内自带 Controller / Service / Mapper / Entity）
    │       ├── user/               UserProfile / UserProfileMapper（跨模块共享的用户档案读模型）
    │       ├── article/            文章聚合根：发布门禁、详情、缓存预热
    │       │   ├── ArticleController / ArticleService / CacheWarmupService
    │       │   ├── Article / ArticleMapper / ArticleTag / ArticleTagMapper / Tag / TagMapper
    │       │   └── event/ArticlePublishedEvent
    │       ├── like/               点赞削峰
    │       │   ├── LikeController / LikeService / LikeProducer / LikeAggregator / LikeConsumer
    │       │   ├── ArticleLike / ArticleLikeMapper / LikeCountDelta
    │       │   └── event/LikeEvent / UserLikedEvent
    │       ├── feed/               推流 + 关注关系
    │       │   ├── FeedController / FeedService / BigKeySplitter / FeedMergeService / FeedItem / FeedCursor
    │       │   ├── FollowController / FollowService / UserFollow / UserFollowMapper
    │       │   └── event/UserFollowedEvent
    │       ├── comment/            评论互动
    │       │   ├── CommentController / CommentService / CommentRanker / CommentPage / CommentRedisKeys
    │       │   ├── Comment / CommentMapper / CommentLikeDelta
    │       │   └── event/CommentPublishedEvent
    │       ├── compliance/         内容合规
    │       │   ├── ComplianceController / AuditService / PunishmentService / ContentRiskAnalyzer
    │       │   ├── SensitiveWordFilter / TextNormalizer / SimHash / ComplianceProperties / ...
    │       │   ├── AuditTask / ViolationRecord / UserPunishment + 对应 Mapper
    │       │   └── event/ArticleApprovedEvent / ArticleTakenDownEvent
    │       ├── donate/             公益打赏（本地事务表 + T+1 对账）
    │       │   ├── DonateController / DonateService / DonateReconcileJob / FoundationClient / DTO
    │       │   └── DonateRecord / DonateLocalRecord / ReconcileReport / UserWallet + 对应 Mapper
    │       ├── notification/       通知中心
    │       │   ├── NotificationController / NotificationService / NotificationListener
    │       │   ├── NotificationProducer / NotificationConsumer / NotificationType / NotifyRedisKeys
    │       │   ├── Notification / NotificationMapper
    │       │   └── event/NotifyEvent
    │       ├── recommend/          推荐模块（独立可插拔）
    │       │   ├── RecommendController / RecommendService / RecommendProperties / RecRedisKeys
    │       │   ├── RecExposure / RecFeedback / RecArticleScanMapper / RecExposureMapper / RecFeedbackMapper
    │       │   ├── UserInterest / UserInterestMapper
    │       │   ├── event/          ArticleTakenDownListener（下架清理推荐索引）
    │       │   ├── model/          Candidate / RecallContext / RecommendPage
    │       │   ├── recall/         RecallChannel(接口) / Hot / Follow / Interest / CoLike / Fresh
    │       │   ├── rank/           Ranker / RankFeatures
    │       │   ├── diversify/      Diversifier
    │       │   ├── filter/         ExposureFilter
    │       │   ├── profile/        InterestProfileService / ItemSimilarityService
    │       │   ├── feedback/       RecommendFeedbackService / RecommendPersistenceBuffer
    │       │   └── pipeline/       RecommendPipeline / CandidatePoolMaintainer
    │       └── ops/                CacheController（缓存预热 / 热点榜 / 点赞刷盘运维接口）
    └── resources/
        ├── application.yml
        ├── lua/           like.lua / heavy_keeper.lua / token_bucket.lua / rec_interest.lua
        │                  comment_like.lua / notify_agg.lua
        ├── mapper/        按模块分目录：article/ like/ feed/ comment/ donate/ recommend/
        │                  （mapper-locations: classpath*:/mapper/**/*.xml，XML 内一律写全限定类名）
        └── db/            schema.sql（既有四大模块）
                           rec_schema.sql（推荐模块独立表）
                           rec_demo_data.sql（推荐模块演示数据，可选）
                           increment_schema.sql（增量改造：审核工单 / 违规 / 处罚 / 评论 / 通知）

docs/
├── 项目架构说明书.md        分层架构 / 模块地图 / 运行时视图 / 数据架构 / ADR / 容错矩阵 / 演进路线
└── 需求核心链路说明书.md     L1–L9 端到端时序 / 规则 / 状态 / 异常 / 验收要点（AC）

src/test/java/com/health/social/modules/
├── compliance/
│   ├── SensitiveWordFilterTest.java  词库加载 / DFA 命中 / 变形对抗（空格、符号、全角、繁体、零宽）
│   ├── ContentRiskAnalyzerTest.java  分级判定 / 资质校验 / 联系方式正则 / 多条叠加拦截
│   └── SimHashTest.java              相同文本 / 近似重复 / 无关文本距离
├── comment/CommentRankerTest.java    半衰期 / 互动权重 / 同分新评论靠前
├── feed/FeedMergeServicePagingTest.java  Feed 归并分页
└── recommend/
    ├── rank/RankerTest.java          排序特征单测（Wilson / 半衰期 / 冷启动权重 / 负反馈）
    └── diversify/DiversifierTest.java 打散单测（作者与标签约束 / 一定填满 / 不改输入）
```

---

## 五、关键配置（`application.yml`）

| 配置 | 默认 | 含义 |
|---|---|---|
| `health.hot.depth` / `width` / `top-n` | 4 / 100000 / 100 | HeavyKeeper 行数、桶数、榜单大小 |
| `health.hot.refresh-interval-ms` | 30000 | 热点集合刷新 + refreshAhead 周期 |
| `health.cache.l1-ttl-seconds` | 300 | Caffeine TTL（5 分钟） |
| `health.cache.l2-ttl-seconds` | 600 | Redis TTL（带随机抖动） |
| `health.like.batch-size` | 500 | 聚合刷盘条数阈值 |
| `health.like.flush-interval-ms` | 5000 | 聚合刷盘时间阈值 |
| `health.like.max-retry` / `retry-delay-ms` | 3 / 10000 | 最大重试次数、延迟重试 TTL |
| `health.feed.big-v-follower-threshold` | 50000 | 推/拉模式分界粉丝数 |
| `health.feed.bucket-ms` | 21600000 | 大 V 时间分桶跨度（6 小时） |
| `health.ratelimit.normal-rate` / `doctor-rate` | 20 / 100 | 分级令牌生成速率 |
| `health.donate.reconcile-cron` | `0 30 2 * * ?` | T+1 日终对账时间 |
| `health.recommend.recall-limit-per-channel` | 200 | 单路召回上限（5 路 → 最多 1000 条候选） |
| `health.recommend.candidate-limit` | 800 | 进入排序阶段的候选上限 |
| `health.recommend.freshness-half-life-hours` | 24 | 时间衰减半衰期（小时） |
| `health.recommend.weights.*` | 见 yml | 老用户排序权重档（hot/quality/fresh/interest/follow/author/channel） |
| `health.recommend.cold-start-weights.*` | 见 yml | 冷启动权重档（interest 归零，权重让给 hot/fresh） |
| `health.recommend.max-per-author` / `max-per-tag` | 2 / 3 | 一页内同作者 / 同标签的条数上限（打散） |
| `health.recommend.exposure-window-size` | 2000 | 在线曝光集合保留条数（滑动窗口，决定"多久后可以重推"） |
| `health.recommend.filter-liked` | true | 是否硬过滤已点赞内容 |
| `health.recommend.interest-cap` | 10.0 | 兴趣分上限 |
| `health.recommend.sim-rebuild-cron` | `0 */10 * * * ?` | 相似度（标签 Jaccard）重建周期 |
| `health.recommend.pool-reconcile-cron` | `0 */2 * * * ?` | 候选池兜底扫描周期（事件丢失的保险） |
| `health.recommend.interest-persist-cron` | `0 */5 * * * ?` | 兴趣画像回写 DB 周期 |
| `health.recommend.flush-interval-ms` | 5000 | 曝光/反馈缓冲刷盘间隔 |

---

## 六、生产落地补充清单

- **多实例定时任务**：`@Scheduled` 在多节点会重复执行，需用 Redisson 分布式锁或 XXL-Job 选主
  （涉及：点赞全量回写、打赏重试、T+1 对账、热点 refreshAhead；
  推荐模块的候选池扫描 / 相似度重建 / 兴趣回写已内置 Redisson 锁选主）。
- **监控**：`GET /cache/stats` 的 `l1HitRate` 是核心 KPI，建议接入 Micrometer + Prometheus；
  低于阈值时自动调大 `l1-max-size` 或缩短 `refresh-interval-ms`。
- **优雅停机**：进程退出前调用 `POST /cache/like/flush`，把缓冲区剩余数据落库。
- **缓存穿透**：空值标记之上，可对文章 ID 叠加布隆过滤器。
- **Cluster**：HeavyKeeper 的两个 key 已用 `{article}` hash tag 保证同 slot；
  大 V 分片故意不加 tag 以打散热点。

### 推荐模块专项

- **相似度替换点**：`ItemSimilarityService.rebuildContentSimilarity()` 目前用"标签 Jaccard"近似行为相似度，
  属于单机可行的近线方案。生产应换成"离线集群（Spark/Flink）产出共现矩阵 → 灌回 `rec:sim:*`"，
  召回通道 / 排序 / 打散都不需要改。
- **排序升级路径**：`Ranker` 是显式加权线性模型。等 `t_rec_exposure` / `t_rec_feedback`
  积累到足够样本后，可替换为 LR/GBDT —— 特征工程已在 `RankFeatures` 里做完了，只改一个类。
- **曝光上报压力**：当前由服务端在返回结果时上报，N 条曝光 = N 次 `INCR`。
  曝光量比点击量大两个数量级，真实平台通常改为**客户端埋点上报 + 服务端离线聚合**，
  并改用 `executePipelined` 把 N 次往返压成 1 次。
- **兴趣画像冷启动**：新用户兴趣为空时会走冷启动权重档（偏热点/新鲜）。
  可进一步接入"注册时选择兴趣标签"，把冷启动窗口缩短。
- **候选池容量**：`pool-max-size` 默认 5000，是按"单机 Redis + 演示规模"设的。
  上量后应改为"按时间窗口 + 分片"（参考推流模块 `BigKeySplitter` 的做法），避免单个 ZSet 变成大 key。
- **监控**：`GET /recommend/stats` 暴露了候选池规模、水位线、曝光数、缓冲积压；
  建议再补两个核心指标：**各召回通道的命中量与最终贡献占比**（`PipelineResult.channelHits` 已产出，
  接 Micrometer 即可）、**曝光→点击→点赞的漏斗转化率**（由 `t_rec_exposure` / `t_rec_feedback` 离线算）。
