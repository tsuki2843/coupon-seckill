# Coupon Seckill —— 聚焦写路径一致性的优惠券领取系统

## 定位

以「Redis Lua 原子预扣 → 本地消息表 → RocketMQ 异步落库 → 消费幂等 → 定时对账」为主链路的优惠券领取系统。
Redis 是预扣计数层，MySQL 的 `user_coupon` 是最终账本；“已受理”≠“已领取”，中间态通过查询接口对用户可见。

## 核心链路

```
POST /coupon/claim
  → 批次校验
  → Redis Lua：状态 + 时间 + 限领 + 扣库存（原子）
  → 插入 local_message(INIT)；插入失败同步回补 Redis，返回失败不承诺
  → Job 条件更新抢占后投递 MQ（INIT→SENT）
  → 消费者：幂等表 + user_coupon 落库 + 消息置 CONSUMED
  → GET /coupon/record 轮询 PROCESSING / SUCCESS / FAILED
  → ReconcileJob（1 分钟）：以 DB 为准单向修复 Redis，偏差超阈值只告警
```

## 技术栈

| 组件 | 版本 |
|---|---|
| JDK | 17+（本机用 JDK 23 验证） |
| Spring Boot | 4.0.10 |
| MyBatis-Plus | 3.5.18（`mybatis-plus-spring-boot4-starter`） |
| MySQL | 8.0（宿主机端口 3307） |
| Redis | 8.10（容器镜像，端口 6379） |
| RocketMQ | 5.3.4（NameServer 9876 / Broker 10911） |
| 构建 | Maven Wrapper（`mvnw` / `mvnw.cmd`），Docker Compose |

## 快速开始

### 0. 前置

- JDK 17 及以上（`java -version`）
- Docker Desktop

### 1. 启动依赖

```bash
docker compose up -d
docker compose ps
```

首次启动时 MySQL 会自动执行 `docker/mysql/init/01-schema.sql`（建表 + 种子数据：模板 1001、批次 2001），**不需要手动导入**。
宿主机端口：MySQL `3307`、Redis `6379`、RocketMQ `9876/10911`。

> `docker/rocketmq/broker.conf` 里的 `namesrvAddr=rocketmq-name-server:9876`、`brokerIP1=127.0.0.1` 是按“应用跑在宿主机上”配置的。如果把应用也塞进 compose，需要改成容器网络内的地址。

### 2. 确认 broker 已注册

```bash
docker exec coupon-rocketmq-broker sh -c "cd /home/rocketmq/rocketmq-5.3.4/bin && sh mqadmin clusterList -n rocketmq-name-server:9876"
```

能看到 `broker-a 127.0.0.1:10911` 再启动应用；看不到就先 `docker restart coupon-rocketmq-broker`。否则投递会报 `No route info of this topic`。

### 3. 启动应用

```bash
./mvnw spring-boot:run        # Windows: .\mvnw.cmd spring-boot:run
```

启动时 `WarmUpRunner` 会把未结束批次的库存 / 状态写进 Redis。

### 4. 冒烟

仓库里的 `src/main/java/org/example/couponseckill/test.http` 可以直接在 IDEA 里点。

```bash
# 领券
curl -X POST http://127.0.0.1:8080/coupon/claim \
  -H "Content-Type: application/json" \
  -H "X-User-Id: 30001" \
  -d '{"templateId":1001,"batchId":2001}'

# 查结果（requestId 用上一步返回值）
curl "http://127.0.0.1:8080/coupon/record?requestId=2130xxxxxxxxxxxx" \
  -H "X-User-Id: 30001"
```

### 5. 重置数据

种子批次的时间是「容器初始化当天 ±1 天」，隔天再演示会返回 `4004 已结束`，压测 / 演示前刷新一下：

```sql
update coupon_batch
set start_time = date_sub(now(), interval 1 hour),
    end_time   = date_add(now(), interval 1 day),
    status     = 1
where id = 2001;

delete from local_message;
delete from user_coupon;
delete from consume_idempotent;
```

Redis 侧清掉 `coupon:{2001}:*`（或本地直接 `redis-cli FLUSHDB`），重启应用会自动重新预热。

## API

统一响应体（HTTP 状态码恒为 200，业务错误看 `code`）：

```json
{ "code": 0, "msg": "ok", "data": { } }
```

| 方法 | 路径 | Header | 说明 |
|---|---|---|---|
| POST | `/coupon/claim` | `X-User-Id` | body：`{"templateId":1001,"batchId":2001}`，返回 `requestId` |
| GET | `/coupon/record?requestId=xxx` | `X-User-Id` | 查询领取状态 |
| POST | `/admin/coupon/warmup/{batchId}` | - | 手动预热单个批次的 Redis 库存 / 状态 |

领券成功响应（异步链路，此时还没落库）：

```json
{ "code": 0, "msg": "ok", "data": { "requestId": "2130978300567535618", "status": "PROCESSING" } }
```

查询结果三态：

```json
{ "code": 0, "msg": "ok", "data": { "requestId": "213...", "status": "SUCCESS", "couponId": 2130978...., "message": null } }
```

`status`：`PROCESSING`（INIT/SENT）、`SUCCESS`（CONSUMED，带 `couponId`）、`FAILED`（FAILED/DEAD）。

## 错误码

| code | 含义 |
|---|---|
| 0 | 成功 |
| 4000 | 参数错误 / 越权查询 |
| 4001 | 库存不足 |
| 4002 | 重复领取 |
| 4003 | 活动未开始 |
| 4004 | 活动已结束 |
| 4005 | 系统繁忙（本地消息落库失败、轮询限流） |
| 4006 | 批次不存在 |
| 500 | 未捕获异常（`GlobalExceptionHandler` 兜底） |

查询接口按用户限流：1 秒最多 10 次，超了返回 `4005`。

## 设计要点

- **三层防重**：Redis 集合、`(user_id, template_id, batch_id)` 唯一索引、消费幂等表，同键同格式
- **消息可靠**：本地消息表 + 条件更新抢占（防多实例重复投递）+ 退避重试 + 超限回补前先查 DB
- **回补幂等**：`SREM` 成功才 `INCR`，重复回补不加库存
- **消费分级**：失败未超限 → 写 `next_retry_time` 后 ACK，由 Job 重投；写重试记录也失败 → 抛异常让 MQ 重投兜底
- **对账口径**：`expected = total_stock - dbIssued - inflight`，在途必须扣掉；偏差在阈值内直接修 Redis，超阈值只告警
- **Cluster 预埋**：`coupon:{batchId}:*` 同 HashTag，上集群不改脚本
- **查询防刷**：三态 + 终态缓存（60s）+ 处理中缓存（2s）+ 用户维度限流 + 归属校验

## 压测与故障注入

| 场景 | 结果 |
|---|---|
| 200 并发 × 1000 请求抢 100 库存 | 成功 100 / 库存不足 900 / 重复 0 / 错误 0；P50 ≈ 150ms、P95/P99 ≈ 2.2s，QPS ≈ 300–350 |
| 最终状态 | Redis 库存 0 + DB 发券 100 + 在途 0 = 100，三方对平 |
| 短时停 broker（重试预算内） | 消息停在 SENT 并退避重试，恢复后自动 CONSUMED |
| 持续失败超过重试预算 | 置 FAILED、回补 Redis，查询接口返回 FAILED |

> 压测数字来自本机（Windows + JDK 23 + Docker Desktop），每次运行会上下浮动，以 `./mvnw test -Dtest=EndToEndPressureTest` 的实时输出为准。

复现压测：

```bash
./mvnw test -Dtest=EndToEndPressureTest
```

故障注入（短时停 broker）：

```bash
docker stop coupon-rocketmq-broker
# 发一笔领券请求，观察 local_message.status=1、retry_count 递增、日志出现 mq send failed
docker start coupon-rocketmq-broker
# 看日志出现 init sent ok / retry sent ok，随后 consume success
```

重试预算是 `max-retry=5` 次、退避 `5s/10s/15s/20s/25s`，约 75 秒；停太久会直接置 FAILED 并回补，不会无限重试。

## 日志关键字

| 事件 | 日志 |
|---|---|
| 首次投递成功 | `init sent ok, requestId=...` |
| 重试投递成功 | `retry sent ok, requestId=...` |
| 消费落库成功 | `consume success, requestId=...` |
| 超限回补 | `rollback after ...` |
| 对账修复 / 告警 | `reconcile fixed, ...`、`[ALERT] ...` |
| 启动预热 | `warmUp 批次...`、`warmUpAll ...` |

## 项目结构

```
coupon-seckill/
├── docker/                     # MySQL 初始化 SQL、RocketMQ broker.conf
├── docker-compose.yml
├── src/main/java/org/example/couponseckill/
│   ├── controller/             # claim / record / warmup
│   ├── service/                # 领券编排、Lua 预扣、消费、查询、对账、告警
│   ├── mq/                     # producer / consumer / 消息体
│   ├── job/                    # 本地消息投递重试、定时对账
│   ├── mapper/ entity/ dto/    # MyBatis-Plus
│   ├── constant/ common/ config/
│   ├── test.http               # 冒烟请求
│   └── CouponApplication.java
├── src/main/resources/
│   ├── lua/pre_deduct.lua      # 原子预扣
│   ├── lua/rollback.lua        # 幂等回补
│   └── application.yml
└── src/test/java/...           # 单测 + 端到端压测
```

## 配置项

| 配置 | 默认 | 说明 |
|---|---|---|
| `coupon.claim.max-retry` | 5 | 投递 / 消费失败的最大重试次数 |
| `coupon.claim.retry-backoff-seconds` | 5 | 退避基数，第 n 次重试等待 `n × base` 秒 |
| `coupon.reconcile.cron` | `0 */1 * * * ?` | 对账频率 |
| `coupon.reconcile.diff-threshold` | 5 | 超过该偏差只告警不修 Redis |
| `coupon.inflight-alert-minutes` | 5 | INIT/SENT 停留多久触发在途告警 |
| `coupon.poll.*` | - | 预留给前端轮询的参数，后端暂未读取 |

## 测试

```bash
./mvnw test                              # 全量：5 个用例
./mvnw test -Dtest=EndToEndPressureTest  # 只跑端到端压测
```

- `CouponRedisServiceTest`：Lua 预扣并发不超卖、同用户只成功一次、回补幂等
- `CouponClaimServiceTest`：本地消息落库失败时回补 Redis 并返回 4005
- `EndToEndPressureTest`：HTTP 全链路压测 + 三方对平校验

测试会连**本机真实的** MySQL / Redis / RocketMQ，并清空 `batch_id=2001` 的业务数据，请只对本地库执行。
压测开始时会自动把批次 2001 的时间窗刷新到 `now ± 1h`，不依赖种子数据的有效期。

## 已知限制

- **无鉴权**：`X-User-Id` 直接信任，仅用于演示；生产应由网关 / JWT 注入。
- **告警只落日志**：`AlertService` 目前打 `ERROR` 日志，未接钉钉 / 邮件。
- **对账单机全表扫**：按批次逐个查，生产应分页 + 只扫进行中 / 刚结束的批次。
- **单机假设**：投递 Job 用条件更新防多实例重复，但未做分布式调度；Redis 为单机计数，Cluster 只做了 HashTag 预留，未实测。
- **未实现核销 / 过期**：`user_coupon.status` 仅预留。
- **无前端**：用 `test.http` / curl 验证。
- **demo 配置**：数据库 root 密码 `123456`，不要用于公网。

## 常见问题

**1. `MQClientException: No route info of this topic`**
broker 没注册到 nameserver，多半是 `broker.conf` 的 `namesrvAddr` 写错或 broker 没起来。用上面的 `clusterList` 命令确认。

**2. 领券返回 `4004`**
批次过期。按「重置数据」刷新 `start_time/end_time`。

**3. 返回 `4005`**
可能是本地消息落库失败（回补后返回），也可能是查询接口 1 秒 10 次的轮询限流。

**4. 启动报 `ConflictingBeanDefinitionException: warmUpRunner`**
包名调整后 `target` 里残留旧 class，`mvn clean` 或 IDEA `Build → Rebuild Project`。

**5. JDK 21+ 编译报「找不到符号 log / getXxx」**
javac 21 起不再自动运行 classpath 上的注解处理器。本项目 `pom.xml` 已配置 `proc=full` + `annotationProcessorPaths`，IDEA 里还需确认 `Settings → Build → Compiler → Annotation Processors` 已启用。

**6. Windows 上 broker 地址解析失败**
`host.docker.internal` 在宿主机不一定能解析，本项目 `brokerIP1` 用 `127.0.0.1`，依赖 10911 端口映射。

**7. 压测偶发 `ConnectException`**
本机 200 并发会撞 Tomcat accept 队列 / Windows 端口回收，压测客户端已做一次连接级重试；多次出现可降低并发或调大 `server.tomcat.accept-count`。

## 声明

学习 / 演示项目，聚焦领券写路径的一致性与幂等，未做完整电商权限、核销与运营后台。
