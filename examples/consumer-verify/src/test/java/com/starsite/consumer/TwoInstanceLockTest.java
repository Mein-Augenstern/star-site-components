package com.starsite.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import com.xp.starsite.lock.LockProperties;
import com.xp.starsite.lock.client.LockClient;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 双实例互斥验证：同一应用启动两个实例（同一 JVM = 同主机、同 PID，等价于容器里
 * 两个 PID 相同的副本），使用缺省配置（不显式配 owner-id）争同一把锁。
 *
 * <p>回归：缺省持锁者标识曾是"应用名@pid"，两个实例标识相同 → 被判为重入，
 * 两个实例同时持有同一把锁，互斥整体失效。
 *
 * @author consumer-verify
 */
class TwoInstanceLockTest {

    /** 本用例启动的上下文（逆序关闭） */
    private final List<ConfigurableApplicationContext> contexts = new ArrayList<>();

    /** 收尾：关闭本用例启动的全部上下文 */
    @AfterEach
    void closeContexts() {
        for (int i = contexts.size() - 1; i >= 0; i--) {
            contexts.get(i).close();
        }
    }

    /**
     * 以命令行参数形式的覆盖项启动一个应用实例（命令行参数优先级最高——高于 application.yml；
     * SpringApplicationBuilder.properties 只是默认属性，会被 application.yml 覆盖）。
     *
     * @param overrides 覆盖项（key, value 交替）
     * @return 已启动的上下文
     */
    private ConfigurableApplicationContext boot(String... overrides) {
        List<String> args = new ArrayList<>();
        args.add("--spring.main.banner-mode=off");
        args.add("--logging.level.root=warn");
        for (int i = 0; i < overrides.length; i += 2) {
            args.add("--" + overrides[i] + "=" + overrides[i + 1]);
        }
        ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ConsumerVerifyApp.class)
                .web(WebApplicationType.NONE)
                .run(args.toArray(new String[0]));
        contexts.add(ctx);
        return ctx;
    }

    /** 同应用名、同 PID 的两个实例：缺省标识互不相同；A 持锁期间 B 拿不到，A 释放后 B 才拿到 */
    @Test
    void twoReplicasWithSamePidExcludeEachOther() {
        ConfigurableApplicationContext replicaA = boot(
                "starsite.sequence.mode", "standalone", "starsite.sequence.worker-id", "1");
        ConfigurableApplicationContext replicaB = boot(
                "starsite.sequence.mode", "standalone", "starsite.sequence.worker-id", "2");
        LockClient a = replicaA.getBean(LockClient.class);
        LockClient b = replicaB.getBean(LockClient.class);
        String ownerA = replicaA.getBean(LockProperties.class).getOwnerId();
        String ownerB = replicaB.getBean(LockProperties.class).getOwnerId();

        assertThat(ownerA).as("缺省持锁者标识应逐实例唯一").isNotEqualTo(ownerB);

        String lockName = "two-instance-lock";
        assertThat(a.tryLock(lockName)).isTrue();
        assertThat(b.tryLock(lockName)).as("A 持锁期间 B 不应获得同一把锁").isFalse();
        a.unlock(lockName);
        assertThat(b.tryLock(lockName)).as("A 释放后 B 才能获得").isTrue();
        b.unlock(lockName);
    }
}
