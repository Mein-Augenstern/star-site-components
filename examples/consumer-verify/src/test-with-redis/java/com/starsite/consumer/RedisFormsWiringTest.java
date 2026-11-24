package com.starsite.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.xp.starsite.idempotent.store.IdempotentStore;
import com.xp.starsite.idempotent.store.redis.RedisIdempotentStore;
import com.xp.starsite.lock.client.LockClient;
import com.xp.starsite.lock.store.redis.RedisLockClient;
import com.xp.starsite.quota.store.QuotaStore;
import com.xp.starsite.quota.store.redis.RedisQuotaStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 形态装配验证（仅 -Pwith-redis -Dconsumer.withRedis=true 时运行）：
 * classpath 有 spring-data-redis 且显式配置 redis 形态 → 三个支持 Redis 的组件
 * 装配 Redis 实现。
 *
 * <p>Redis 模板用替身（验证的是装配，不连接真实 Redis）。
 *
 * @author consumer-verify
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "starsite.idempotent.store=redis",
    "starsite.quota.store=redis",
    "starsite.lock.mode=redis"
})
@EnabledIfSystemProperty(named = "consumer.withRedis", matches = "true")
class RedisFormsWiringTest {

    /**
     * Redis 模板替身配置。必须是 @TestConfiguration：测试类里出现普通 @Configuration 时，
     * 测试框架会以它作为全部配置而不再查找 @SpringBootApplication，自动装配整体缺席。
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class RedisStubConfig {

        /**
         * Redis 字符串模板替身。
         *
         * @return 替身
         */
        @Bean
        StringRedisTemplate stringRedisTemplate() {
            return mock(StringRedisTemplate.class);
        }
    }

    /** 幂等存储 */
    @Autowired
    private IdempotentStore idempotentStore;

    /** 配额存储 */
    @Autowired
    private QuotaStore quotaStore;

    /** 分布式锁 */
    @Autowired
    private LockClient lockClient;

    /** 三个组件均装配 Redis 实现 */
    @Test
    void redisFormsAreWired() {
        assertThat(idempotentStore).isInstanceOf(RedisIdempotentStore.class);
        assertThat(quotaStore).isInstanceOf(RedisQuotaStore.class);
        assertThat(lockClient).isInstanceOf(RedisLockClient.class);
    }
}
