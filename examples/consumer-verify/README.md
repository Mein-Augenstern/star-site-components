# consumer-verify：消费方端到端验证

以**全新项目**的视角接入七组件——只依赖已安装/已发布的构件，不含任何组件内部代码，
断言的是**行为**而不只是 Bean 装配。CI 用它守住三件事：

| 验证什么 | 用例 |
|---|---|
| 不引 Redis 依赖的 MySQL 消费方能启动（用户手册主路径） | `ConsumerVerifyTest` |
| 同应用的两个实例（同 PID，等价于容器副本）缺省配置下互斥 | `TwoInstanceLockTest` |
| 显式配 redis 形态但缺依赖时，报错指出缺哪个依赖 | `RedisDependencyTest` |
| classpath 有 Redis 时三个组件装配 Redis 实现 | `RedisFormsWiringTest`（`-Pwith-redis`） |

## 运行

先在仓库根目录安装组件（版本须与 `pom.xml` 的 `starsite.version` 一致）：

```bash
mvn -B install -DskipTests
```

再按下表运行（任选）：

| 组合 | 命令 | 构建用 JDK |
|---|---|---|
| Boot 2.7 + JDK 8（默认形态） | `mvn -f examples/consumer-verify/pom.xml test` | JDK 8 |
| Boot 2.7 + JDK 8 + Redis 依赖 | `mvn -f examples/consumer-verify/pom.xml -Pwith-redis -Dconsumer.withRedis=true test` | JDK 8 |
| Boot 3.2 + JDK 21 + Redis 依赖 | `mvn -f examples/consumer-verify/pom.xml -Pboot3,with-redis -Dconsumer.withRedis=true test` | JDK 21 |

## 说明

- 库用 H2 内存库（`MODE=MySQL`）代替 MySQL，便于零依赖复现。`async_command` 表由
  `schema.sql` 创建（组件的 MySQL DDL 含 H2 不识别的语法，已关闭 `init-ddl`）。
- `schedule / idempotent / quota / tuner` 走 memory 形态（其 DDL 含 H2 不支持的 `KEY COMMENT`）。
- `starsite.version` 与组件版本不一致时依赖解析失败——这即是示例版本漂移的告警。
