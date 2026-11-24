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
package com.xp.starsite.lock.model;

import java.lang.management.ManagementFactory;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 缺省持锁者标识生成（starter 回填用）：{@code 应用名@主机名:pid#随机串}。
 *
 * <p>标识是重入计数的粒度——标识相同的实例互相重入、彼此不互斥，所以缺省值必须
 * <b>逐进程唯一</b>。早期缺省值"应用名@pid"在容器环境不成立：同一服务的各副本里
 * Java 进程的 PID 相同（entrypoint 直启时通常是 1），全部副本被当成同一个持有者，
 * 互斥整体失效。现版三要素叠加：
 * </p>
 * <ul>
 *   <li>主机名与 pid 取自 JVM 名（{@code pid@主机名}）——JVM 内只解析一次，其后直取；
 *       同主机多进程靠 pid 区分；</li>
 *   <li>随机串（8 位十六进制）兜底同主机、同 PID 的不同进程——容器副本、主机名
 *       不可解析（回落 unknown）等场景下仍保持唯一。</li>
 * </ul>
 *
 * <p>代价：进程重启后新进程不能重入旧进程遗留的锁（须等 TTL 过期）——旧进程若还
 * 活着本就该被互斥，这是预期语义。
 *
 * @author muyi
 * @date 2026/11/24
 */
public final class LockOwnerIds {

    /** 应用名缺省回落值（spring.application.name 未配置时） */
    private static final String UNKNOWN_APP = "unknown";

    /** 随机串长度（8 位十六进制 = 32 位随机空间） */
    private static final int NONCE_HEX_LEN = 8;

    /**
     * 工具类，禁止实例化。
     */
    private LockOwnerIds() {
    }

    /**
     * 生成逐进程唯一的缺省持锁者标识。
     *
     * @param appName 应用名（空值回落 unknown）
     * @return 形如 {@code order-svc@pod-7f9d:1#3fa9c2e1} 的标识
     */
    public static String generate(String appName) {
        String vmName = ManagementFactory.getRuntimeMXBean().getName();
        int at = vmName.indexOf('@');
        String pid = at > 0 ? vmName.substring(0, at) : vmName;
        String host = at > 0 ? vmName.substring(at + 1) : UNKNOWN_APP;
        String app = appName == null || appName.trim().isEmpty() ? UNKNOWN_APP : appName.trim();
        String nonce = String.format("%0" + NONCE_HEX_LEN + "x",
                ThreadLocalRandom.current().nextInt());
        return app + "@" + host + ":" + pid + "#" + nonce;
    }
}
