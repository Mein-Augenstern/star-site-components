package com.starsite.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import com.xp.starsite.asynccmd.client.AsyncCommandClient;
import com.xp.starsite.asynccmd.model.AsyncCommand;
import com.xp.starsite.idempotent.api.IdempotentClient;
import com.xp.starsite.idempotent.api.IdempotentResult;
import com.xp.starsite.lock.client.LockClient;
import com.xp.starsite.quota.api.QuotaClient;
import com.xp.starsite.quota.api.QuotaExceededException;
import com.xp.starsite.schedule.api.ScheduleClient;
import com.xp.starsite.sequence.facade.StarsiteIdGenerator;
import com.xp.starsite.tuner.api.TunerClient;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 消费方端到端验证（默认形态：不引 Redis 依赖、Boot 2.7.18）。
 *
 * <p>验证点：
 * <ul>
 *   <li>七组件在全新工程中装配——classpath 没有 spring-data-redis 时同样能启动
 *       （回归：幂等/配额 starter 的方法签名曾直接引用 Redis 类型，MySQL 消费方启动即崩）</li>
 *   <li>行为断言而不只是 Bean 存在：发号递增、锁的获取与释放、配额拒超额、
 *       异步命令"提交 → 认领 → 执行 → 成功"、幂等"首次执行 + 回放"</li>
 * </ul>
 *
 * @author consumer-verify
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ConsumerVerifyTest {

    /** 雪花 ID 发号器 */
    @Autowired
    private StarsiteIdGenerator idGenerator;

    /** 分布式锁 */
    @Autowired
    private LockClient lockClient;

    /** 异步命令 */
    @Autowired
    private AsyncCommandClient asyncCommandClient;

    /** 验证用执行器 */
    @Autowired
    private EchoExecutor echoExecutor;

    /** 定时任务 */
    @Autowired
    private ScheduleClient scheduleClient;

    /** API 幂等键 */
    @Autowired
    private IdempotentClient idempotentClient;

    /** 余额型配额 */
    @Autowired
    private QuotaClient quotaClient;

    /** 线程池治理 */
    @Autowired
    private TunerClient tunerClient;

    /** 七组件门面全部装配（无 Redis 依赖的 MySQL 消费方形态） */
    @Test
    void allSevenComponentsWiredWithoutRedisDependency() {
        assertThat(idGenerator).isNotNull();
        assertThat(lockClient).isNotNull();
        assertThat(asyncCommandClient).isNotNull();
        assertThat(scheduleClient).isNotNull();
        assertThat(idempotentClient).isNotNull();
        assertThat(quotaClient).isNotNull();
        assertThat(tunerClient).isNotNull();
    }

    /** sequence 端到端：发号递增 */
    @Test
    void sequenceIssuesIncreasingIds() {
        long first = idGenerator.next();
        long second = idGenerator.next();
        assertThat(first).isPositive();
        assertThat(second).isGreaterThan(first);
        assertThat(idGenerator.nextStr()).isNotBlank();
    }

    /** lock 端到端：获取、释放后可再次获取 */
    @Test
    void lockAcquiresAndReleases() {
        assertThat(lockClient.tryLock("consumer-verify-lock")).isTrue();
        lockClient.unlock("consumer-verify-lock");
        assertThat(lockClient.tryLock("consumer-verify-lock")).isTrue();
        lockClient.unlock("consumer-verify-lock");
    }

    /** quota 端到端：建户 + 占用 + 恰好满额 + 超额拒绝 */
    @Test
    void quotaRejectsOverdraft() {
        quotaClient.init("consumer-verify-quota", 100);
        assertThat(quotaClient.occupy("consumer-verify-quota", 60).getAvailable()).isEqualTo(40);
        assertThat(quotaClient.occupy("consumer-verify-quota", 40).getAvailable()).isZero();
        try {
            quotaClient.occupy("consumer-verify-quota", 1);
            throw new AssertionError("should exceed");
        } catch (QuotaExceededException expected) {
            assertThat(expected.getAvailable()).isZero();
        }
    }

    /** async-command 端到端：提交 PENDING → 调度认领 → 执行器执行 → SUCCESS */
    @Test
    void asyncCommandIsClaimedAndExecuted() throws Exception {
        AsyncCommand submitted = asyncCommandClient.submit("verify-echo", "order-1001",
                "{\"amount\":1}");
        assertThat(submitted.getStatus()).isEqualTo(AsyncCommand.PENDING);
        assertThat(echoExecutor.await("order-1001", 15, TimeUnit.SECONDS))
                .as("调度线程应认领并执行该命令").isTrue();
        AsyncCommand done = asyncCommandClient.findById(submitted.getId());
        assertThat(done.getStatus()).isEqualTo(AsyncCommand.SUCCESS);
    }

    /** idempotent 端到端：首次执行落结果，同键重复请求回放首次结果（动作零执行） */
    @Test
    void idempotentGuardExecutesOnceThenReplays() {
        AtomicInteger executions = new AtomicInteger();
        IdempotentResult first = idempotentClient.guard("consumer-verify", "order-2002", () -> {
            executions.incrementAndGet();
            return "payload-1";
        });
        IdempotentResult second = idempotentClient.guard("consumer-verify", "order-2002", () -> {
            executions.incrementAndGet();
            return "payload-2";
        });
        assertThat(first.isExecuted()).isTrue();
        assertThat(second.isReplayed()).isTrue();
        assertThat(second.getPayload()).isEqualTo("payload-1");
        assertThat(executions.get()).isEqualTo(1);
    }
}
