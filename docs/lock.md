# lock · 分布式锁

> [← 返回概览](../README.md)

多实例互斥的标准件：DB 唯一键形态（无 Redis 依赖）与 Redis 形态（SETNX + TTL + Lua 释放）一套 API，
async-command 的 LEADER 选主也走它。

## 配置与使用

```yaml
starsite:
  lock:
    mode: mysql              # 默认；需 MyBatis 环境 + DataSource + sequence starter（锁行主键发号）
    # mode: redis         # 需 StringRedisTemplate
    table-name: starsite_lock
    ttl-ms: 30000         # 持锁 TTL（过期即让位——锁持有者崩溃后最长等一个 TTL）
    # owner-id:           # 缺省回填 应用名@主机名:pid#随机串（逐进程唯一）；仅需要跨实例逻辑重入时才显式配置
    # fail-open: true     # 默认 true：存储异常放行；false=原样抛出异常（fail-closed）
    # redis-key-prefix: starsite:lock:
```

> **mysql 形态的隐式依赖清单（OBS-103，压测实证）**：`mybatis-spring-boot-starter`
> + `DataSource` + `starsite-sequence` starter + Mapper XML 扫描
> （`mybatis.mapper-locations: classpath:com/xp/starsite/**/mybatis/*.xml`）。
> lock 的 mysql 实现走 MyBatis mapper（ScheduleLockMapper），与 async/sequence 的
> JDBC 路径不同；缺 MyBatis 装配时启动期即报
> `starsite.lock.mode=mysql 需要 ScheduleLockMapper Bean`（fail-fast，消息含修复指引）。
> redis 形态则完全不需要上述依赖。

```java
@RequiredArgsConstructor
class NightlyJob {
    private final LockClient lockClient;

    void run() {
        if (lockClient.tryLock("nightly-settle", 3_000)) {  // 限时等待：3s 内他方释放则获得；0=非阻塞

            try {
                // 只有持锁实例进入（TTL 内其余实例 tryLock 返回 false）
            } finally {
                lockClient.unlock("nightly-settle");    // 仅持锁者能释放
            }
        }
    }
}
```

## 语义清单

- **DB 形态**：`lock_name` 唯一键单行 UPDATE 原子抢占（空/过期/自己持锁三种命中）；种子播种有实例内记忆（性能提示而非正确性依据）——未抢到时校验锁行存活性，外部删行自动重播种重试自愈，无需重启
- **限时等待获取**：`tryLock(name, waitMillis)`——立即尝试 + 窗口内轮询重试（100ms 间隔；无公平性，故障策略逐次生效；中断恢复标记返回 false）
- **可重入（ownerId 粒度，存储端计数）**：持有层数存于锁表 hold_count 列（DB）/Redis hash（field=ownerId）——同 ownerId 跨实例共享同一份计数，嵌套作用域的内层 unlock 只递减，归零才真正释放
- **缺省持有者标识逐进程唯一**：`应用名@主机名:pid#随机串`。标识是重入粒度——标识相同的实例互相重入、不互斥，所以缺省值必须逐进程唯一；旧缺省值"应用名@pid"在容器内各副本相同（PID 通常都是 1），互斥整体失效（0.3.0 修正）
- **SQL 全索引命中**：锁表仅 PK(id)+uk(lock_name) 最小索引集（争锁/释放均为单条原子 UPDATE，含重入计数递增/递减），争锁/释放/查询全部 lock_name 点查，无扫描无慢 SQL（索引完备性有单测断言）
- **Redis 形态**：hash 结构（key=锁名，field=ownerId，value=持有层数），争锁/重入/续期与按层释放各由一段 Lua 脚本原子完成
- **故障策略（db 与 redis 同契约）**：默认 `fail-open`——锁存储异常时放行（宁可多实例竞争不停摆，上层幂等兜底），WARN 可见；`fail-open=false` 时为 `fail-closed`——异常原样抛出，调用方按"未获锁"处理，适用于互斥是正确性前提的场景（如记账、扣减）。unlock 的异常两种策略下都只告警不抛（锁等 TTL 自然过期）

## 看门狗自动续期（可选）

```yaml
starsite:
  lock:
    watchdog-enabled: true   # 默认 false；长任务持锁跨 TTL 场景
```

启用后 `LockClient` 自动包装为 `WatchdogLockClient`——每 TTL/3 自动续期一次，
长任务不再需要手工多次 tryLock；续期失败（锁被他方抢占）自动停止并记 WARN。

## 全量配置（前缀 starsite.lock）

| 键 | 默认 | 说明 |
|---|---|---|
| `enabled` | true | 总开关 |
| `mode` | mysql | mysql / redis |
| `table-name` | starsite_lock | db 锁表（通用互斥，不绑定调度场景） |
| `ttl-ms` | 30000 | 持锁 TTL |
| `owner-id` | 应用名@主机名:pid#随机串 | 持锁者标识（逐进程唯一；显式配置用于跨实例逻辑重入） |
| `fail-open` | true | 存储异常时放行；false=抛出异常（fail-closed） |
| `redis-key-prefix` | starsite:lock: | redis 键前缀 |
| `init-ddl` | true | db 形态自动建表 |
| `watchdog-enabled` | false | 看门狗自动续期（每 TTL/3） |
