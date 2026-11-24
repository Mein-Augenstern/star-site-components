# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.3.0] — 2026-11-24

七组件齐备（idempotent / quota / tuner 落地）+ JDK 8 基线 + 一轮开源评审的全部整改。
相对 0.2.3：运行基线由 JDK 17 降为 JDK 8，新增三个组件，含两处行为变更（见 Changed）。

### Fixed
- **锁的缺省持有者标识在容器内跨副本相同（互斥失效）**：缺省值为"应用名@pid"，容器内
  各副本的 Java 进程 PID 相同 → 全部副本被判为同一持有者而互相重入。实测同一应用的两个
  实例可同时持有同一把锁，`@StarsiteScheduled` 的恰一执行随之失效。改为
  `应用名@主机名:pid#随机串`（`LockOwnerIds`），逐进程唯一；显式配置 `owner-id` 的行为
  不变。**升级注意**：滚动升级期间新版本进程不能重入旧版本进程遗留的锁，须等其 TTL
  （默认 30s）过期
- **不引 Redis 依赖的消费方启动即崩**：idempotent / quota starter 的主配置类方法签名直接
  引用 `StringRedisTemplate`——Spring 解析 @Bean 方法签名时该类型不在 classpath 即抛
  `TypeNotPresentException`，哪怕 store 不是 redis（Boot 2.7 与 3.2 均复现；BUG-001 同型
  问题的漏改）。改为"自有类型工厂 + 嵌套 `@ConditionalOnClass` 配置类"；此外
  `lock.mode=redis` / `idempotent.store=redis` / `quota.store=redis` 缺依赖时均给出
  指明依赖的明确报错（lock 此前只报"缺少 LockClient Bean"）
- **看门狗重入时误停续期**：`WatchdogLockClient` 的内层 unlock 无条件停止看门狗，外层仍在
  临界区却不再续期——长任务超 TTL 后锁被其他实例抢占。改为重入深度计数、归零才停；
  续期任务按状态对象身份拆卸（续期失败与同进程重抢交错时不再误拆新持有者的续期）；
  并发首抢恰一注册
- **幂等等待路径误耗竞态轮次**：在飞等待的轮询轮占用了 MAX_ATTEMPTS（16），动作超过
  约 1.6s 时并发请求等不到 CONFLICT 先抛 IllegalStateException。等待轮不再计数，
  仅由等待窗口约束
- **sequence 取号零行静默返回**：`__global__` 计数行缺失时 UPDATE 影响 0 行，
  `LAST_INSERT_ID()` 读回 0 或连接池陈旧值，多服务同号（JDBC 与 MyBatis 两种分配器）。
  改为显式拒绝并给出播种指引
- **schedule 同实例双提交**：inFlight 标记为 check-then-act，手动触发与定时 tick 并发时
  同一任务可被提交两次。改为 CAS 置位
- **async-command 健康端点**：存储异常时抛出致 `/actuator/health` 返回 500；改为
  DOWN + 错误明细
- **schedule 并发恰一测试的替身竞态**（仅测试）：替身锁"先计尝试次数、后占位"，败者在两句
  之间被抢占时胜者会提前释放，双方都执行——JDK 21 负载下偶发失败。计数改到占位之后
- **idempotent 代际令牌时序精度 bug**（demo 实证）：引擎用带纳秒的 LocalDateTime 做键
  窗口边界，MySQL DATETIME 秒精度截断后 complete 的 expire_at 等值条件永不命中——
  终态落不下去（行滞留 PROCESSING，后续同键请求等成 CONFLICT）。修法：窗口边界统一
  归整到秒（windowEnd），代际令牌在 DATETIME/定长 ISO/memory 三形态精度一致
- **sequence 装配循环依赖**（demo 实证）：扩展口拉齐后主发号器急切解析分配器 Bean，
  MyBatis 分配器工厂又急切解析发号器写审计行主键——环。修法：MyBatis 分配器的审计
  行发号改惰性解析（分配时才取，取不到回自举雪花——自举兜底本为此设计）；顺带修正
  存量暗坑：mode=mysql + MyBatis 在场时分配器 Bean 此前建而未用（租约实际走 raw JDBC）
- **demo README 存量坑**：步骤 1 的 docker run 未建 starsite_demo 库（compose 文件才有）
  ——补 MYSQL_DATABASE；demo 升级五组件（新增幂等下单端点与回放演示）

### Added
- **消费方端到端验证 `examples/consumer-verify`**（取代原 boot27-verify）：以全新工程的
  视角接入七组件并断言**行为**而不只是 Bean 装配——无 Redis 依赖的 MySQL 消费方启动、
  发号递增、锁获取释放、配额拒超额、异步命令"提交 → 认领 → 执行 → 成功"、幂等
  "首次执行 + 回放"、同 PID 双实例互斥、显式 redis 形态缺依赖时的报错指引。CI 矩阵：
  Boot 2.7 × JDK 8（真实 JDK 8，此前 CI 从未在 JDK 8 上启动过 Spring 上下文）、
  Boot 3.2 × JDK 21，各有无 Redis 依赖
- **依赖字节码门禁**：maven-enforcer `enforceBytecodeVersion`（maxJdkVersion=1.8）在
  validate 阶段拦截 Java 9+ 字节码的依赖——"JDK 8 可用"由机器把关（已用 mybatis-spring
  3.x 坏例验证拦截）
- **lock 故障策略开关 `starsite.lock.fail-open`**（默认 true）：`false` 时争锁异常原样
  抛出（fail-closed），db / redis 同契约；互斥是正确性前提的场景（记账、扣减）适用
- **用户手册 docs/user-guide.md**：新项目 3 分钟接入手册——三种接入形态（MySQL/
  Redis/单机）依赖清单、全量配置键参考（七组件）、各组件最小使用示例（可直接 copy）、
  组合拳（quota+idempotent 防超防重 / schedule+async 定时+重试）、排障 FAQ（启动
  快速失败对照表）、生产部署检查清单（JDBC 超时/连接池公式/retention/fail-open）。
  README 双语快速开始挂链接。
- **tuner 组件 v0.1（七号组件，2026-11-14）**：线程池参数预案与治理——没有配置中心的
  团队的 DynamicTp 替代（市面方案均依赖 Nacos/Apollo 或独立 Server）。预案/窗口/绑定/
  审计四表模型；窗口生效=纯时间函数（startCron.nextAfter>endCron.nextAfter 判定，多实例
  各自求值天然收敛，无推送无 misfire）；条件应用（与池现值对比，no-op 不调 setter 不写
  审计；收缩先降 core 再降 max/扩张先抬 max——JDK core<=max 双向顺序，设计期误判被
  测试连抓两次）；per-host 变更审计（合规留痕：10 实例切换=10 行真实账面）；admin 端点
  （三级鉴权 async 同款）；cron 复用 schedule 解析器（family 内部复用是特性）。21 项
  单测 + 真库 IT 5 项。v2：可变容量队列（美团方案）/健康度联动/审批钩子。
  交付当天巡检质询补修：applyPool 的"读现值→比 lastApplied→调 setter→写审计"在
  poll/admin/register 三路并发下非原子（双读旧值=重复审计假变更）——per-pool 锁
  串行化修复 + 8 线程并发 reload 恰 1 条审计锁定测试。
- **tuner v0.2（V2 全量）**：① 可变容量队列 ResizableCapacityLinkedBlockingQueue
  （capacity volatile + setCapacity——收缩软水位线不驱逐；并发准入精确性 16 线程恰满
  测试；实现见 Changed 的许可整改条目）② 生效优先级补自适应层（冷却防抖，命中改写审计
  source=ADAPTIVE——审计流如实记录日历/紧急/手动完整历史）③ 三 SPI：
  TunerAdaptiveRule（健康度联动——规则业务定）/ TunerApprovalHook（变更审批门，
  DENY 不应用不审计）/ TunerAlarmHook（活跃度/队列水位越阈告警，冷却防风暴）④
  审计 retention（默认关，两步法清理）+ 四表 schema 校验（BUG-009 补账）。
  编码期实证修 4 处：RCLBQ take/poll/drainTo 的条件锁归属（IllegalMonitorStateException
  连抓——notFull 属 putLock）/ snapshotOf⇄resolveTarget 无限递归（StackOverflowError——
  base 解析层断环）/ Memory 审计重包装丢队列字段 / 自适应 source 标记错位。
- **quota 组件 v0.1（六号组件，2026-11-14）**：余额型配额——防超额的通用内核
  （信贷"防超贷"痛点剥领域后的抽象：额度/库存/席位/保证金/令牌池同一抽象）。
  五原子操作（占用/释放/冻结/解冻/冻结转占用单语句换位）+ 恒不变式
  occupied+frozen≤total（多实例并发下超量必拒——正确性全部在存储端原子操作：
  表形态=不变式在 WHERE 内的条件 UPDATE，Redis=单段 Lua，memory=compute 原子块）；
  异常定责三分类（Exceeded 带可用量可展示 / State=业务记账错乱防御性拒绝 / NotFound
  fail-fast 不猜建户）；init 幂等保留现量 + adjustTotal 降额保护；四形态
  （jdbc/mybatis/memory/redis）+ D14 布局 + 四载体条件对齐测试 + 16 线程并发不变式
  边界测试（恰 10 成功 6 拒）；35 项单测 + 真库 IT 5 项。
- **idempotent 组件 v0.1（五号组件）**：API 幂等键，Stripe 同款语义——同一键重复请求
  **恰一执行 + 首次成功结果回放**（不只是拦截）。`@StarsiteIdempotent(key = "#orderId")`
  注解路径（SpEL 键 + Jackson 回放 + 启动期缺 Jackson 快速失败）与 `IdempotentClient.guard`
  门面路径（载荷自管，core 零 JSON 依赖）；uk(scope,idem_key) INSERT 原子认领 +
  条件回收（FAILED/过期/停滞三合一）+ **代际令牌双条件守卫**（complete/fail 须匹配本代
  expire_at——回收是原地重置，仅 status 守卫分不出新旧认领者）；键记忆窗口 24h（Stripe
  同款，过期即键遗忘重执行）、失败释放键重执行、在飞等待（目睹失败返回摘要不自动重跑
  ——防重试风暴）、崩溃遗留惰性自愈；retention 过期看护默认开（瞬态去重状态非业务数据，
  OBS-111 教训前置）；jdbc/mybatis/memory 三 store 等价 + 结构校验 fail-fast + 健康端点
  （FAILED 不判 DOWN——可重试业务自然态，与 async 死信语义区分）。47 项单测 + 真库 IT。
- **idempotent redis 形态（2026-11-13）**：`store=redis`——hash 六字段 + 四段 Lua
  原生原子（脚本外置 `resources/sql/idempotent-*.lua`，与 lock 同形），**TTL 即键记忆
  窗口**（认领 PEXPIRE，过期清理 Redis 原生承担）；时间值定长 ISO 串做 Lua 比较
  （字节序即时间序，免 epoch 换算与时区陷阱）；观测降级——countByStatus 保持缺省 -1 /
  purgeExpired 缺省 0，健康端点对负值省略微报；`redis-key-prefix` 配置（starsite:idem:）；
  显式 store=redis 缺 StringRedisTemplate 启动期快速失败（不静默降级）。
- **第三方存储扩展指南**（docs/idempotent.md §5.5）：三层通道——MySQL 兼容库
  （OceanBase/TBase-MySQL）jdbc 直用、方言差异库实现 `IdempotentSql` Bean 换方言、
  完全异构存储实现 `IdempotentStore` SPI（四原子操作硬契约）注册 Bean 全链路复用。
- **全组件扩展指南**（docs/extension.md，公司内部落地专用）：三层接入通道
  （L1 配置换连 / L2 方言 Bean / L3 SPI 实现 + Bean 让位）+ 七组件扩展点清单
  （SPI/方言/硬契约逐项）+ 内部落地检查清单 + TBase 方言/内部锁服务/平台机器位三示例。
- **sequence 扩展口拉齐**：自定义 `WorkerIdAllocator` Bean 此前仅 mysql+mybatis 路径
  让位——拉齐为**所有形态**（standalone/mysql-jdbc/redis）Bean 优先于内置构建
  （公司内部平台/ZK/StatefulSet 序号发机器位即插即用）。

### Changed
- **JDK 8 基线**：全部 14 模块以 `--release 8` 编译，运行基线由 JDK 17 降为 JDK 8（从源码
  构建仍需 JDK 11+——Spotless 插件的类加载要求）。Spring Boot 构建基线改为 2.7.18，
  starter 经 `spring.factories` 与 imports 双通道注册：Boot 2.7.x 与 3.2.x 均验证可用
  （3.2.4 实测）
- **依赖字节码净化**：mybatis-spring 3.0.3（Java 17 字节码）→ 2.1.2；lock 两模块的
  spring-data-redis 不再硬钉 3.2.4，随 Boot BOM。此前二者在 JDK 21 上编译不报错，
  只有 JDK 8 消费方运行期才会失败
- **lock redis 形态的故障策略（行为变更）**：此前存储异常裸抛，现与 db 形态同契约——
  默认放行（fail-open）。需要"异常即拒绝"的设 `fail-open=false`；相关文档里"切 redis
  形态可规避放行"的说法已不再成立
- **ResizableCapacityLinkedBlockingQueue 改为独立实现（许可整改）**：原实现是 OpenJDK
  LinkedBlockingQueue（GPLv2+CE）的逐行移植，文件头却只有 Apache-2.0 且无 NOTICE。
  改为"JDK 无界队列（只调用公开 API）+ 准入锁"的独立实现，不含 JDK 源码，全库保持纯
  Apache-2.0；不再实现 `Serializable`（javadoc 原本即声明不做序列化）
- **实例标识解析**（idempotent / schedule / tuner）：主机名与 pid 取自 JVM 名并在进程内
  缓存——此前每次构造引擎都做一次主机名反解，反解慢的机器上每个引擎多卡数秒
- **README / 文档 / POM 描述与现状对齐**：此前首页仍写 JDK 17+ / Boot 3.2、英文版标注
  JDK 8 不支持、快速开始的版本为 0.1.0-SNAPSHOT 且缺 tuner
- **存储实现拆包并归位抽象包下**（SNAPSHOT 阶段 breaking，五组件统一）：`store/`
  （sequence 为 `allocator/`）作为独立抽象包只放契约层（Store SPI + 方言接口 + 值对象），
  实现作为其**子包**（开闭原则：契约对修改关闭，新增存储=新增子包零改动）——
  `store.jdbc`/`store.memory`/`store.redis`/`store.mybatis`，lock 另有 `store.db`，
  sequence 为 `allocator.mysql`/`allocator.redis`/`allocator.standalone`/`allocator.mybatis`。
  包名变更影响直接 import 实现类的消费方（走 SPI/门面/Bean 注入的不受影响）；
  Mapper XML 同包发现（D3）随子包迁移同步
- **idempotent SPI 终态操作改自然键寻址**（SNAPSHOT 阶段 breaking）：complete/fail
  签名从 `(long id, expireAt, ...)` 改为 `(scope, idemKey, expireAt, ...)`——表形态
  uk 命中与 Redis 形态存储键同一寻址位，SPI 一套签名服务全部形态（第三方扩展不受
  自增主键假设约束）
- **IdempotentStore 观测方法降级为缺省实现**：countByStatus 缺省 -1（不支持全库计数
  的形态如 redis 不必硬扫）、purgeExpired 缺省 0（自带原生过期的形态无需清理）——
  SPI 扩展方按自家存储能力选择覆写
- **maven-compiler-plugin 开启 `-parameters`**（spring-boot-starter-parent 3.2+ 同款默认）：
  Spring Framework 6.1 移除 LocalVariableTableParameterNameDiscoverer——无该标志参数名不可
  反射，idempotent 组件的 SpEL 键 `#orderId` 依赖之（BPP 另配 `#p0`/`#a0` 位置引用兜底）

## [0.2.3] — 2026-10-31

Loop 压测（8 轮循环 + 环境采样）产出的完整性修复。

### Added
- **retention 终态行清理（OBS-111）**：loop 压测实证 SUCCESS/DEAD 行无清理机制、
  单日堆近 4000 行、表无限累积。新增 `starsite.async-command.retention-enabled /
  retention-days(7) / retention-batch-size(500)`——默认关（不动用户数据的安全默认，
  生产强烈建议开启）；调度器每小时窗口低频触发，两步法批量删除（分片红线合规）+
  满批追赶（单窗口最多 20 轮，真机验证 3451 条积压单窗口 7 轮清光）；
  PENDING/RUNNING 永不清理；JDBC/InMemory/MyBatis 三实现等价。

## [0.2.2] — 2026-10-31

分片形态实装（distributed-sharding.md 路线 A · ShardingSphere Proxy 5.4.1）产出的兼容性演进。

### Changed
- **崩溃回收改两步法**（`UPDATE..LIMIT` → `SELECT id LIMIT` + `IN` 回收）：单条
  UPDATE..LIMIT 不被分片中间件支持（ShardingSphere ERROR 20046——全局 LIMIT 语义在
  多分片路由下不成立）。两步法 SELECT..LIMIT 广播后按片归并（每片各取 limit 条），
  单表形态行为不变。JDBC 与 MyBatis 两路径同步（三形态等价铁律）。
- **方言 XML 路径迁移** `resources/sql/mysql/` → `resources/dialect/mysql/`：
  ShardingSphere Standalone JDBC 仓储按 classpath `sql` 目录枚举并 JAXB 解组 XML
  （期待其自身 `<sql>` 方言脚本），与组件 `<dialect>` 根元素正面冲突。迁移后语义更准
  （方言配置而非 SQL 脚本），DDL `.sql` 与 Lua 不受影响。

### Verified（1 库 × 10 表实机，经 Gateway 生产链路）
- 分片均衡：200 条命令均匀落 10 片（19~21 条/片，偏差 <10%）
- 互斥路由：锁名 hash 散布多片（同键恒定同片，互斥语义与单表等价）
- 租约/LAST_INSERT_ID 过 proxy 正常（workerId 全局唯一分配）
- fan-out 认领广播 + 满批追赶在分片下正常（951 条积压清零，0 错误）
- 吞吐代价：proxy 形态较直连 -20~30%（独立进程网络跳 + SQL 解析改写，符合社区经验）

## [0.2.1] — 2026-10-31

生产链路压测（Gateway → bench-service → MySQL 实机）产出的修复与增强批次。

### Fixed
- **BUG-008**: starter 的 `AsyncCommandAdminController` 类级 `@RestController` 会被宿主
  `scanBasePackages` 宽扫描直接实例化，绕过 `admin-enabled=false` 条件装配导致启动失败
  ——改为类级 `@ResponseBody`（非 stereotype，不被扫描；MVC 识别/JSON 语义不变）
- **BUG-009**: 存储结构漂移静默失败——全部 5 个建表点（lock、async×2 路径、sequence×2 路径）
  增加启动期结构校验：表存在但缺契约列 → fail-fast 并给出迁移指引（旧结构曾导致
  workerId 静默回落 hash 撞号、调度器每 5s bad SQL grammar 且命令永久积压）
- **BUG-006**: bench L3 可重入 0/1000——双层真因：H2Infra 的 mapper session 被
  try-with-resources 关闭（fail-open 掩盖异常）+ 全场景固定种子 id=1 主键冲突致锁行缺失
- **BUG-007**: bench A2/A3 构造器不匹配——已随 4 参便捷构造器解决，本轮 bench 实测确认

### Changed
- **OBS-101**: async 调度器满批追赶——认领满批时连续认领直到清空或达 8 轮上限
  （追赶吞吐 8×batch/interval）；默认 `batch-size` 10 → 50（750 条积压消化从 ~6 分钟
  降至秒级，生产链路压测实证）
- **OBS-102**: lock 限时等待自适应退避——重试间隔 10ms 起步逐次翻倍、封顶 100ms
  （16 线程争抢下 P95 从 ~3×100ms 轮询量化长尾降一个量级；高争抢节奏与旧版一致）
- **OBS-103**: lock 文档标注 mysql 形态的完整依赖清单（mybatis-spring-boot-starter +
  DataSource + sequence starter + mapper-locations）

## [Unreleased]

### Added (0.2.0)
- Lock: watchdog auto-renewal (`WatchdogLockClient` decorator + `starsite.lock.watchdog-enabled=true`)
  — automatically renews lock TTL every TTL/3 for long-running tasks
- Sequence: Redis workerId lease (`RedisWorkerIdAllocator` + `starsite.sequence.mode=redis`)
  — atomic INCR allocation, sub-millisecond, for teams with Redis but no MySQL
- Lock: admin client (forceRelease / findHolder / listHeldLocks / getLockInfo)

### Changed (0.2.0)
- BREAKING: config key unification — `store: jdbc|memory` → `mode: mysql|standalone` (async-command);
  `mode: db` → `mode: mysql` (lock); three components now share unified vocabulary `mode=standalone|mysql|redis`
- JDK target lowered from 21 to 17 (Spring Boot 3 minimum, broader compatibility)
- sequence starter changed from `provided` to `compile` scope (single-component users no longer hit missing StarsiteIdGenerator)

### Fixed (0.2.0)
- MyBatisMysqlWorkerIdAllocator: retry null → throw exception (was silently defaulting workerId=1)
- MyBatisAsyncCommandStore.reclaimStale: hardcoded clock → injected TimeSource (parity with JdbcStore)
- DemoController: Map.of null name → NPE (normalized upfront)
- Multiple stale javadoc fixes (.properties→.xml, GeneratedKeyHolder residue, dangling @link)

### Added
- Sequence: snowflake ID generator with clock-backward clamping (CLAMP/FAIL)
- Sequence: MySQL workerId lease (`__global__` pool + `LAST_INSERT_ID` atomic increment)
- Async-command: token-claim scheduling with exponential backoff retry + dead letter
- Async-command: three execution modes (SCHEDULED / ASYNC_POOL / IMMEDIATE)
- Async-command: batch executor support
- Async-command: distributed scheduling modes (COMPETING / LEADER / EXTERNAL)
- Async-command: Micrometer metrics + health indicator + admin endpoints
- Lock: reentrant distributed lock (DB `hold_count` column / Redis hash)
- Lock: timed wait acquisition (`tryLock(name, waitMillis)`)
- Lock: row-loss self-healing
- Lock: admin client (force release / list held locks / diagnostics)
- All: MyBatis adapter (Mapper XML auto-discovery via same-package convention)
- All: SQL externalization (Mapper XML + dialect XML + Lua files)
- All: index completeness unit test assertions
- All: list/detail column separation (payload TEXT excluded from list queries)

### Changed
- Lock table renamed from `component_schedule_lock` to `starsite_lock`
- README restructured: 87-line overview + detailed docs in `docs/`

## [0.1.0] - TBD
