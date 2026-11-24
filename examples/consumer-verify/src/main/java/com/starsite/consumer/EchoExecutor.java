package com.starsite.consumer;

import com.xp.starsite.asynccmd.executor.AsyncCommandExecutor;
import com.xp.starsite.asynccmd.model.AsyncCommand;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * 验证用执行器：记录被执行命令的业务键（端到端断言"提交 → 认领 → 执行 → 成功"）。
 *
 * @author consumer-verify
 */
@Component
public class EchoExecutor implements AsyncCommandExecutor {

    /** 已执行的业务键 */
    private final Set<String> executed = ConcurrentHashMap.newKeySet();

    /**
     * 路由键（提交命令时的 cmdType）。
     *
     * @return 命令类型
     */
    @Override
    public String type() {
        return "verify-echo";
    }

    /**
     * 执行（记录业务键即视为成功；抛异常=失败重试）。
     *
     * @param cmd 命令
     */
    @Override
    public void execute(AsyncCommand cmd) {
        executed.add(cmd.getBizKey());
    }

    /**
     * 等待某业务键被执行（轮询，限时）。
     *
     * @param bizKey 业务键
     * @param timeout 最长等待
     * @param unit   时长单位
     * @return true 限时内已执行；false 超时
     * @throws InterruptedException 等待中被中断
     */
    public boolean await(String bizKey, long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (!executed.contains(bizKey)) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            Thread.sleep(20L);
        }
        return true;
    }
}
