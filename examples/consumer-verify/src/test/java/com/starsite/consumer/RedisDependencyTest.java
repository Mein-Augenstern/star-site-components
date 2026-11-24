package com.starsite.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Redis 依赖缺失时的启动行为（classpath 无 spring-data-redis 的形态）。
 *
 * <p>回归：幂等/配额 starter 曾在主配置类的方法签名里直接引用 Redis 类型——
 * 不引 Redis 依赖的消费方即使不用 redis 形态也启动即崩（TypeNotPresentException）。
 * 正确行为：不配 redis 形态时零感知（见 {@link ConsumerVerifyTest}）；显式配了 redis
 * 形态则快速失败并给出引导，而不是报一个无关的 Bean 缺失。
 *
 * @author consumer-verify
 */
@DisabledIfSystemProperty(named = "consumer.withRedis", matches = "true")
class RedisDependencyTest {

    /**
     * 以单条覆盖项（命令行参数——优先级高于 application.yml）启动应用，返回启动失败的原因。
     *
     * @param key   配置键
     * @param value 配置值
     * @return 启动失败异常
     */
    private static Throwable startupFailure(String key, String value) {
        try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(ConsumerVerifyApp.class)
                .web(WebApplicationType.NONE)
                .run("--spring.main.banner-mode=off", "--logging.level.root=error",
                        "--" + key + "=" + value)) {
            throw new AssertionError("显式配置 redis 形态但未引依赖，应启动失败: " + key);
        } catch (RuntimeException expected) {
            return expected;
        }
    }

    /** 显式配置 redis 形态但 classpath 无 spring-data-redis：快速失败，报错指出缺哪个依赖 */
    @Test
    void explicitRedisFormWithoutDependencyFailsWithGuidance() {
        String[][] forms = {
            {"starsite.idempotent.store", "redis"},
            {"starsite.quota.store", "redis"},
            {"starsite.lock.mode", "redis"},
        };
        for (String[] form : forms) {
            Throwable failure = startupFailure(form[0], form[1]);
            assertThat(failure)
                    .as(form[0] + "=redis 缺依赖时的报错应给出引导")
                    .hasStackTraceContaining("spring-boot-starter-data-redis");
        }
    }
}
