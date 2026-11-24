package com.starsite.consumer;

import com.xp.starsite.asynccmd.executor.AsyncCommandExecutor;
import com.xp.starsite.asynccmd.model.AsyncCommand;
import org.springframework.stereotype.Component;

/**
 * 验证用执行器：路由键 verify-echo，执行即成功（抛异常=失败重试）。
 *
 * <p>不做"本实例执行了哪条命令"的记录：Spring 测试会缓存先前测试类的应用上下文，
 * 它们与本上下文共用同一个库，命令可能被其中任一实例的调度线程认领执行。
 *
 * @author consumer-verify
 */
@Component
public class EchoExecutor implements AsyncCommandExecutor {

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
     * 执行（空实现——命令进入本方法即视为成功）。
     *
     * @param cmd 命令
     */
    @Override
    public void execute(AsyncCommand cmd) {
        // 执行即成功
    }
}
