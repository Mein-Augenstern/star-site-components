/*
 * Copyright 2026 muyi
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.xp.starsite.lock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.xp.starsite.lock.client.LockClient;
import com.xp.starsite.lock.store.mybatis.ScheduleLockMapper;
import com.xp.starsite.lock.store.redis.RedisLockClient;
import com.xp.starsite.sequence.facade.StarsiteIdGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 锁 starter 自动装配单测：db/redis 双形态选择、关键依赖缺失快速失败、
 * ownerId 缺省回填（逐进程唯一）与显式配置生效、故障策略 fail-open/fail-closed、
 * 总开关让位。
 *
 * @author muyi
 * @date 2026/10/25
 */
class LockAutoConfigurationTest {

    /** 装配跑道（每用例独立容器） */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(LockAutoConfiguration.class));

    /** db 模式（默认）缺 Mapper 快速失败，异常信息提示 MapperScan 排查方向 */
    @Test
    void db模式_缺Mapper_快速失败() {
        runner.run(ctx -> assertThat(ctx).hasFailed()
                .getFailure()
                .hasMessageContaining("ScheduleLockMapper"));
    }

    /** db 模式有 Mapper 但缺 sequence 组件的 StarsiteIdGenerator——锁行主键无来源，快速失败 */
    @Test
    void db模式_缺IdGenerator_快速失败() {
        runner.withBean(ScheduleLockMapper.class, () -> mock(ScheduleLockMapper.class))
                .run(ctx -> assertThat(ctx).hasFailed()
                        .getFailure()
                        .hasMessageContaining("StarsiteIdGenerator"));
    }

    /** redis 模式缺 StringRedisTemplate 快速失败，异常信息提示切回 db */
    @Test
    void redis模式_缺Template_快速失败() {
        runner.withPropertyValues("starsite.lock.mode=redis")
                .run(ctx -> assertThat(ctx).hasFailed()
                        .getFailure()
                        .hasMessageContaining("StringRedisTemplate"));
    }

    /** redis 模式正常装配：RedisLockClient 形态，ownerId 缺省回填 应用名@主机名:pid#随机串 */
    @Test
    void redis模式_正常装配_owner回填应用名加pid() {
        runner.withPropertyValues("starsite.lock.mode=redis", "spring.application.name=demo-lock")
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(LockClient.class);
                    assertThat(ctx.getBean(LockClient.class)).isInstanceOf(RedisLockClient.class);
                    // ownerId 未显式配置时回填 应用名@主机名:pid#随机串（多实例持锁主体可区分、可追溯）
                    assertThat(ctx.getBean(LockProperties.class).getOwnerId())
                            .startsWith("demo-lock@");
                });
    }

    /** 总开关关闭：完全不装配（无 DB/Redis 依赖的消费方零感知） */
    @Test
    void 关开关_不装配() {
        runner.withPropertyValues("starsite.lock.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(LockClient.class));
    }

    /**
     * db 模式就绪跑道：Mapper 与发号器替身齐备，关闭自动建表（不触库）。
     *
     * @param mapper Mapper 替身
     * @return 跑道
     */
    private ApplicationContextRunner dbReady(ScheduleLockMapper mapper) {
        return runner.withPropertyValues("starsite.lock.init-ddl=false")
                .withBean(ScheduleLockMapper.class, () -> mapper)
                .withBean(StarsiteIdGenerator.class, () -> mock(StarsiteIdGenerator.class));
    }

    /**
     * 缺省持锁者标识逐进程唯一：两次装配（= 两个同应用名、同 PID 的进程，容器副本形态）
     * 得到的标识互不相同——标识相同会互相重入、互斥失效（旧缺省值"应用名@pid"的缺陷）。
     */
    @Test
    void db模式_缺省标识_同应用名同pid的两个进程不相同() {
        String[] owners = new String[2];
        for (int i = 0; i < 2; i++) {
            int idx = i;
            dbReady(mock(ScheduleLockMapper.class))
                    .withPropertyValues("spring.application.name=svc")
                    .run(ctx -> {
                        assertThat(ctx).hasNotFailed();
                        owners[idx] = ctx.getBean(LockProperties.class).getOwnerId();
                    });
        }
        assertThat(owners[0]).startsWith("svc@").contains(":").contains("#");
        assertThat(owners[1]).isNotEqualTo(owners[0]);
    }

    /** 显式配置的 owner-id 原样生效（跨实例逻辑重入的通道不被缺省生成覆盖） */
    @Test
    void db模式_显式ownerId_原样生效() {
        dbReady(mock(ScheduleLockMapper.class))
                .withPropertyValues("starsite.lock.owner-id=billing-group")
                .run(ctx -> assertThat(ctx.getBean(LockProperties.class).getOwnerId())
                        .isEqualTo("billing-group"));
    }

    /** 默认 fail-open：争锁 SQL 异常放行（返回 true） */
    @Test
    void db模式_默认策略_存储异常放行() {
        dbReady(throwingMapper()).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(LockClient.class).tryLock("any")).isTrue();
        });
    }

    /** fail-open=false：争锁 SQL 异常原样抛出（互斥是正确性前提的场景） */
    @Test
    void db模式_failClosed_存储异常抛出() {
        dbReady(throwingMapper())
                .withPropertyValues("starsite.lock.fail-open=false")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThatThrownBy(() -> ctx.getBean(LockClient.class).tryLock("any"))
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessage("db down");
                });
    }

    /**
     * 任意方法调用都抛错的 Mapper 替身（模拟锁库不可用）。
     *
     * @return Mapper 替身
     */
    private static ScheduleLockMapper throwingMapper() {
        return mock(ScheduleLockMapper.class, invocation -> {
            throw new IllegalStateException("db down");
        });
    }
}
