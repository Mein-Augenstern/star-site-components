# tuner · 参数预案与治理（动态线程池）

> **状态：已实现 v0.2（2026-11-14——V2 全量：可变容量队列/健康度联动/审批门/告警/retention；core+starter 29 项测试全绿 + 真库 IT 6 项）**
> [← 返回概览](../README.md)

**一句话**：没有配置中心的团队的动态线程池治理——**预案按时段自动生效 + 变更审计留痕**，
参数源就是 MySQL/内存，零新部署（DynamicTp/Hippo4j 均依赖配置中心或独立 Server）。

```
预案（repayday/daily/batch-window…）
   │ upsert（写入期校验：core≤max / cron 合法 / 预案存在）
   ▼
tuner_preset ──┐
tuner_window ──┤  共享参数源（DB）——多实例轮询同一份
tuner_binding ─┘
   │ 轮询（默认 30s）：version 变更才重载配置；窗口求值每轮都做（时间是自变量）
   ▼
窗口命中求值（纯时间函数）：startCron.nextAfter(t) > endCron.nextAfter(t)
   │ 命中窗口（剩余最长者）> 默认绑定 > 不动（保持基线）
   ▼
条件应用：与池现值对比 → 有差异才调 setter（收缩先降 core 再降 max / 扩张先抬 max）
   ▼
tuner_audit：per-host 变更留痕（10 实例切换=10 行——每行是那台 JVM 的真实账面变化）
```

---

## 1. 为什么是"治理"不是"调参"

金融信贷方法论（docs/tuner-design.md）：通道隔离→容量推演→**日历预案**→健康度联动→**变更治理**→拒绝兜底。DynamicTp/Hippo4j 解决了"怎么调"，本组件补的是信贷/关键系统真正缺的"**何时调（预案日历）、谁批准（审批钩子 v2）、改了什么（per-host 审计）**"。

| 信贷场景 | tuner 用法 |
|---|---|
| 还款日代扣 10 倍洪峰 | `repayday` 预案 + 窗口 cron（每月 10 日 00:00 → 16 日 00:00）自动切换回退 |
| 日终批窗口 | `batch` 预案 + 每日 23:00-24:00 窗口 |
| 合规审计 | tuner_audit 表：谁（host）/何时/旧→新/触发源（SCHEDULE/MANUAL/STARTUP） |

## 2. 使用

### 注册受管池（门面）

```java
@RequiredArgsConstructor
class PoolConfig {
    private final TunerClient tuner;   // 注入即用

    @PostConstruct
    void register() {
        ThreadPoolExecutor daikouPool = new ThreadPoolExecutor(20, 50, 60,
                TimeUnit.SECONDS, new LinkedBlockingQueue<>(1000));
        tuner.register("channel-daikou", daikouPool);   // 注册即快照基线并对齐应生效参数
    }
}
```

### 治理配置（admin 端点或直写 DB）

```bash
curl -X POST localhost:8080/api/admin/tuner/preset -H "X-Starsite-Admin-Token: xxx" \
  -d '{"name":"repayday","core":80,"max":200,"keepAliveSeconds":60}'
curl -X POST .../tuner/window \
  -d '{"poolName":"channel-daikou","presetName":"repayday","startCron":"0 0 0 10 * ?","endCron":"0 0 0 16 * ?"}'
curl -X POST .../tuner/reload   # 立即生效（与自动轮询同一路径，无旁路）
```

### 单机 / 分布式

| | 单机 | 分布式 |
|---|---|---|
| store | memory（零依赖） | jdbc/mybatis（DB 共享参数源） |
| 收敛 | 本 JVM | 各实例独立求值纯时间函数，天然一致 |
| 宕机跨窗口 | 无需 | 状态式求值，重启下一轮自动追平（无 misfire） |

## 3. 语义细则（每个都是刻意决策）

| 语义 | 决策 | 出处 |
|---|---|---|
| 窗口命中 | `startCron.nextAfter(t) > endCron.nextAfter(t)`——只需 nextAfter 无需反推 prev；下一次开始晚于下一次结束 ⟺ 在窗口内 | 复用 schedule cron 解析器（D16） |
| 多窗口重叠 | 命中者中取 endCron.nextAfter 最远（剩余最长）；写入期 WARN 可见 | R1-③ |
| 应用顺序 | **收缩先降 core 再降 max / 扩张先抬 max 再抬 core**（JDK 恒 core≤max；设计期两版误判被测试连抓两次——见 D16） | R1 测试实证 |
| no-op 去重 | 与池现值一致的求值不调 setter 不写审计——治理噪音零容忍 | R1 |
| 应用并发安全 | poll/admin/register 三路并发 applyAll 经 **per-pool 锁串行化**（读现值→比 lastApplied→调 setter→写审计原子）；池 setter 本身由 JDK mainLock 串行——业务线程提交/执行完全无感 | 巡检质询实证 |
| 审计粒度 | 仅实际变更行（per-host）——10 行切换审计是真实性不是冗余 | R1 |
| versionStamp | 秒级精度契约（表形态同秒多写可能同戳，无害多一轮重载）；memory 严格单调 | 真库 IT 实证 |
| 写入期校验 | cron 语法→预案存在→参数合法全 fail-fast（配置错误暴露在治理面而非运行期）；cron 求值失败按"永不触发"处理（不拖垮业务池，WARN 可见） | R2 |
| 基线 | 无绑定无窗口的注册池保持现状（不猜）——注册时快照即基线 | R3 |

## 4. 配置（starsite.tuner.*）

| 键 | 默认 | 说明 |
|---|---|---|
| `enabled` | true | 总开关 |
| `store` | auto | auto/memory/jdbc/mybatis（分布式治理必须 jdbc/mybatis） |
| `table-prefix` | tuner | 治理四表前缀（_preset/_window/_binding/_audit） |
| `poll-interval-seconds` | 30 | 轮询间隔（窗口生效精度上限） |
| `zone` | Asia/Shanghai | 窗口 cron 求值时区 |
| `admin-enabled` | false | 治理端点开关（Web 应用才装配） |
| `admin-base-path` | /api/admin/tuner | 端点基础路径 |
| `admin-token` | 空 | 内置守卫 token（空=自定义 Guard 或放行+WARN——async 三级鉴权同款） |
| `alarm-active-ratio` | 0.9 | 活跃度告警阈值（活跃/max；≥1.1 禁用） |
| `alarm-queue-ratio` | 0.8 | 队列水位告警阈值（仅可变容量队列） |
| `alarm-cooldown-minutes` | 5 | 告警冷却（同池同类型防风暴） |
| `adaptive-cooldown-minutes` | 2 | 自适应冷却（防规则抖动） |
| `audit-retention-days` | 0 | 审计保留天数（0=不清理——合规默认长保留） |
| `audit-purge-batch` | 500 | 审计清理批量 |

## 5. 测试矩阵（21 项 + 真库 IT 5 项）

| 断言 | 覆盖 |
|---|---|
| 无配置保持基线/默认绑定/收缩序/窗口命中切换与回退/边界归属/写入期校验/no-op 去重/启动对齐/并发安全/快照视图 | TunerEngineTest ×10 |
| 方言语句键/建表契约/双载体对齐/memory versionStamp 单调 | TunerSqlMySqlTest ×4 |
| MyBatis H2 CRUD/映射/前缀白名单 | MyBatisTunerStoreTest ×2 |
| 装配：端到端生效/让位/jdbc 形态（H2 四表）/健康明细 | TunerAutoConfigurationTest ×4 |
| RCLBQ：并发准入精确（16 线程×100 恰 100 入）/收缩软水位线/扩容唤醒/put-take 往返/非法容量/TPE 集成拒绝 | ResizableCapacityLinkedBlockingQueueTest ×7 |
| V2 引擎：队列应用+审计队列列/普通队列 WARN 跳过/审批 DENY 不应用不审计/自适应 ADAPTIVE 源+冷却回退+审计流/告警触发+冷却/retention 只清到期 | TunerEngineV2Test ×6 |
| 真库：upsert 幂等/窗口 CRUD/绑定/审计/versionStamp/**retention 两步清理**/前缀白名单 | JdbcTunerStoreIT（-Pit）6 项 |

## 6. V2 能力（2026-11-14 已交付）

### 6.1 可变容量队列（美团方案）

`ResizableCapacityLinkedBlockingQueue`（独立实现：JDK 无界 `LinkedBlockingQueue` 作节点
容器，容量约束由准入锁承担——生产者在锁内完成"判定未满 + 入队"，只调用 JDK 公开 API，
不含 JDK 源码，全库保持纯 Apache-2.0）：给 TPE 提供运行时可调背压水位。构造池时用它，
预案带 `queueCapacity` 即热调——**收缩=软水位线**（已入队元素不丢弃，仅拒新元素直至
消化到新容量）。

```java
// 受管池用可变容量队列
var pool = new ThreadPoolExecutor(2, 4, 60, TimeUnit.SECONDS,
        new ResizableCapacityLinkedBlockingQueue<>(100));
tuner.register("channel-daikou", pool);
// 预案带 queueCapacity → poll 到点自动热调（普通队列 WARN 跳过不炸）
tuner.upsertPreset(new TunerPreset("repayday", 80, 200, 60, 5000));
```

### 6.2 生效优先级（V2 完整链）

**自适应命中（冷却期内）> 窗口 > 默认绑定 > 基线**。自适应规则命中改写审计 source
（ADAPTIVE）——审计流如实记录"日历切换/紧急保护/手动"的完整历史。

### 6.3 三个 SPI（业务语义留给业务）

| SPI | 时机 | 信贷语义 |
|---|---|---|
| `TunerAdaptiveRule` | 每轮 poll 求值（冷却防抖） | 通道 RT 恶化→降并发保护；恢复→回升（决策规则业务定） |
| `TunerApprovalHook` | 变更应用前（DENY 即跳过） | 双人复核/还款日窗口禁改/预案依据说明（流程业务定） |
| `TunerAlarmHook` | 活跃度/队列水位越阈（冷却防风暴） | "拒绝前预警"推钉钉/飞书（通道业务定） |

### 6.4 审计 retention + schema 校验

`audit-retention-days`（默认 0=不清理，合规长保留）+ 到期两步法清理；
建表带四表结构校验（BUG-009 惯例：表存在缺列启动期 fail-fast 含迁移指引）。

## 7. 演进路径

- **v3 议题**：自适应规则持久化（当前仅 Bean 声明式）；告警通道内置（钉钉/飞书 webhook 预置）；池参数建议器（基线+流量画像）
- **何时不用**：已有 Nacos/Apollo → DynamicTp 更全（三方中间件池适配深）；池多到要治理平台 → Hippo4j Server
