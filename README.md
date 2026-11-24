# star-site-components

[![CI](https://github.com/Mein-Augenstern/star-site-components/actions/workflows/ci.yml/badge.svg)](https://github.com/Mein-Augenstern/star-site-components/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-8%2B-orange.svg)](https://openjdk.org/projects/jdk8u/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-2.7%20%7C%203.2-brightgreen.svg)](https://spring.io/projects/spring-boot)

**[English](README.en.md)**

star-site 系列通用组件库：**core（纯库 + MyBatis 可选路径）+ spring-boot-starter（装配）**的开源标准结构，
七个组件均同时考虑**单机与分布式**两种运行形态。引 starter + 配置即用；core 可脱离 Spring Boot 独立引用。

| 组件 | 一句话 | 单机 | 分布式 | 详细文档 |
|---|---|---|---|---|
| **sequence** | 雪花 ID（时钟回拨钳制） | 固定机器位 | MySQL `__global__` 池原子租约 | [docs/sequence.md](docs/sequence.md) |
| **async-command** | 异步命令（令牌认领 / 退避重试 / 死信） | memory 队列 | MySQL 表令牌认领 | [docs/async-command.md](docs/async-command.md) |
| **lock** | 分布式锁（可重入 / 限时等待 / 自愈） | —（天然多实例） | DB 唯一键 / Redis hash | [docs/lock.md](docs/lock.md) |
| **schedule** | 定时任务恰一执行（注解 + 自研 cron + 执行流水） | memory 观测 | 复用 lock 争锁恰一 + run_log | [docs/schedule.md](docs/schedule.md) |
| **idempotent** | API 幂等键（Stripe 同款：拦截 + **结果回放**） | memory 状态机 | MySQL uk 原子认领 / Redis Lua + TTL | [docs/idempotent.md](docs/idempotent.md) |
| **quota** | 余额型配额（五原子操作 + 不变式 occupied+frozen≤total） | memory 原子块 | MySQL 条件 UPDATE / Redis Lua | [docs/quota.md](docs/quota.md) |
| **tuner** | 线程池参数预案与治理（日历预案自动切换 + per-host 审计） | memory | MySQL 轮询拉取（纯时间函数收敛） | [docs/tuner.md](docs/tuner.md) |

```
starsite-sequence ──────► starsite-sequence-spring-boot-starter
starsite-async-command ─► starsite-async-command-spring-boot-starter
starsite-lock ──────────► starsite-lock-spring-boot-starter
starsite-schedule ──────► starsite-schedule-spring-boot-starter
starsite-idempotent ────► starsite-idempotent-spring-boot-starter
starsite-quota ─────────► starsite-quota-spring-boot-starter
starsite-tuner ─────────► starsite-tuner-spring-boot-starter
```

- **JDK 8+** · Spring Boot **2.7.x / 3.2.x**（产物为 `--release 8` 字节码；CI 在真实 JDK 8 + Boot 2.7、JDK 21 + Boot 3.2 上跑消费方端到端验证）· **core 零 Spring Boot 依赖、零 Lombok** · Apache-2.0 · 已在 [star-site-backend](https://github.com/Mein-Augenstern/star-site-backend) 生产接入
- 当前全量 **344 项单测**（14 模块全绿；以 `mvn verify` 实时值为准）
- **公司内部落地/扩展**：[docs/extension.md](docs/extension.md)——三层接入通道（配置换连/方言替换/SPI 实现）+ Bean 让位机制 + 七组件扩展点清单
- **新项目接入**：[docs/user-guide.md](docs/user-guide.md)（三分钟上手）· **当前版本**：0.3.0（变更记录见 [CHANGELOG](CHANGELOG.md)）

## 快速开始

> 📖 **完整用户手册**（新项目接入/依赖清单/全量配置表/使用示例/FAQ/生产清单）：[docs/user-guide.md](docs/user-guide.md)


```xml
<!-- 当前版本 0.3.0；发布到 Maven Central 之前需先从源码安装：mvn install -DskipTests -->
<dependency>
    <groupId>com.xp.starsite</groupId>
    <artifactId>starsite-sequence-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
<dependency>
    <groupId>com.xp.starsite</groupId>
    <artifactId>starsite-async-command-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
<dependency>
    <groupId>com.xp.starsite</groupId>
    <artifactId>starsite-lock-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
<dependency>
    <groupId>com.xp.starsite</groupId>
    <artifactId>starsite-schedule-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
<dependency>
    <groupId>com.xp.starsite</groupId>
    <artifactId>starsite-idempotent-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
<dependency>
    <groupId>com.xp.starsite</groupId>
    <artifactId>starsite-quota-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
<dependency>
    <groupId>com.xp.starsite</groupId>
    <artifactId>starsite-tuner-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
```

无需 `@Import`、无需 `@EnableScheduling`——自动装配完成一切。定时任务加 `@StarsiteScheduled(cron = "0 0 8 * * ?")`
即得全集群恰一执行（详见 [docs/schedule.md](docs/schedule.md)）；下单接口加
`@StarsiteIdempotent(key = "#orderId")` 即得重复请求**恰一执行 + 首次结果回放**（详见 [docs/idempotent.md](docs/idempotent.md)）。
非 Spring Boot 项目引 core 手工组装。
消费方 classpath 有 MyBatis 时**零配置自动切换** MyBatis 存储路径；无 DB 的 WebFlux 网关设
`starsite.async-command.enabled=false` + `starsite.lock.enabled=false` + `starsite.schedule.enabled=false`。

## 组件表规范（七组件统一铁律）

- **物理主键 id 由 sequence 组件发号**（禁 AUTO_INCREMENT）
- **标准时间列 `gmt_create` / `gmt_modified`**
- **SQL 配置外置铁律**：MyBatis 走 Mapper XML（同包路径=零配置）；JDBC 方言走 `resources/sql/mysql/<组件>-mysql.xml`；Redis Lua 走 `resources/sql/*.lua`——Java 零 SQL 字符串
- **高频路径全索引命中**（如 async_command 认领/幂等/认领取回三件套，lock 全点查 uk）
- **分布式状态存储端**：跨实例共享状态必须存存储端（lock 重入计数=hold_count 列 / Redis hash），Pod 本地仅性能提示缓存且带自愈
- **列表/详情分列**：大列（payload TEXT）不进列表查询

## 设计模式速览

| 模式 | 落点 |
|---|---|
| 策略 | WorkerIdAllocator / AsyncCommandStore / LockClient / IdempotentStore——`mode`/`store` 一行配置切形态 |
| 门面 | StarsiteIdGenerator / AsyncCommandClient / LockClient / IdempotentClient——业务只面对一个入口 |
| 适配器 | starter 的 SmartLifecycle 托管（core 零 Spring Boot 依赖） |
| 乐观并发 | DB 令牌认领 / lock_name 唯键单行 UPDATE / 幂等键 uk INSERT 认领 + 条件回收（代际令牌守卫）/ 配额条件 UPDATE（不变式在 WHERE 内） |

`@ConditionalOnMissingBean` 全量让位 · `@ConditionalOnClass` 按 classpath 装配 · 健康检查被动上报。

## 构建与测试

构建需 **JDK 11+**（Spotless 插件的类加载要求），产物是 Java 8 字节码：

```bash
mvn verify                  # 字节码门禁（依赖 class 版本 ≤ Java 8）+ Spotless 门禁 + 全量单测
mvn verify -Pit             # + 真库 IT（Testcontainers MySQL）
mvn spotless:apply          # 规范自动修复
mvn install -DskipTests && \
  mvn -f examples/consumer-verify/pom.xml test   # 消费方端到端验证（可在真实 JDK 8 上运行）
```

CI 另跑消费方验证矩阵：Boot 2.7 × JDK 8、Boot 3.2 × JDK 21，各有无 Redis 依赖两种形态
（[examples/consumer-verify](examples/consumer-verify/README.md)）。

## 代码规范

Spotless 门禁（许可头/导入/空白）· **每个公开方法含 getter/setter 须有 javadoc**（孤例即缺陷） ·
注释写"为什么" · CI 红=不合。详见 [component-builder skill](https://github.com/Mein-Augenstern/constellation/blob/main/skills/component-builder/SKILL.md)。

## 生产部署清单（压测实证）

- **JDBC 超时必配**（故障注入 OBS-106）：URL 加 `connectTimeout=5000&socketTimeout=30000`——
  否则 DB 故障表现为**静默无限挂起**（无 5xx 无拒绝），health 挂死会引发编排连环重启
- **连接池按容量公式**：实例数 × 池上限 ≤ MySQL max_connections；加池只降尾延不提吞吐
  （真瓶颈在 DB 单机写入，OBS-104）
- **K8s 探针分离**：liveness 用进程级，readiness 用分组 health——避免 DB 抖动连环重启全实例（OBS-108）
- **lock 故障策略**：默认 fail-open——锁存储异常时放行（DB 故障恢复瞬间存在互斥击穿窗口，
  OBS-107；db 与 redis 形态同契约），业务侧需幂等兜底。互斥是正确性前提的场景设
  `starsite.lock.fail-open=false`（fail-closed：异常原样抛出，调用方按"未获锁"处理）
- **lock 缺省持有者标识逐进程唯一**（`应用名@主机名:pid#随机串`）——容器内各副本 PID 相同也互不重入；
  仅当需要跨实例逻辑重入时才显式配 `starsite.lock.owner-id`

容量速查与故障形态详见 [性能压测报告](docs/benchmark-report.html) · [完整数据](docs/full-benchmark.md) · [问题清单](docs/bench-findings.md)

## 后续规划

已交付：async 四件套（批量/指标/鉴权/调度三模式 + 满批追赶）· lock 五件套（可重入/限时等待自适退避/看门狗/运维侧门/自愈）·
sequence 三形态（standalone/MySQL 租约/Redis 租约）· 结构校验 fail-fast（BUG-009）· SQL/脚本配置外置 + 索引门禁 ·
backend 生产接入（12 服务）· 生产链路压测 + 极限摸高 + 故障注入全档案 · v0.3.0（JDK 8 基线、
idempotent/quota/tuner 三组件、lock fail-closed 开关与缺省持有者标识修正）

待办：**分布式存储三阶段**（[方案已立项](docs/distributed-sharding.md)：Redis Cluster / 10 库 10 表 → 百库百表 / OceanBase）·
**Maven Central 发布**（解锁他人全新构建，BUG-010）· async 深分页游标化

[← 完整规划清单](docs/roadmap.md) · [← 设计决策记录](docs/design.md) · [← 分布式存储方案](docs/distributed-sharding.md)
