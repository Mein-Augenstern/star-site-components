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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 缺省持锁者标识生成测试：逐进程内逐次唯一（随机串兜底）、格式稳定、
 * 应用名缺省回落。
 *
 * <p>背景：标识是重入计数粒度，标识相同的实例互相重入、不互斥。旧缺省值
 * "应用名@pid"在容器内各副本相同（PID 通常是 1），互斥整体失效——本测试锁定
 * 新缺省值在同一应用名、同一 JVM（= 同主机同 PID）下连续生成也互不相同。
 *
 * @author muyi
 * @date 2026/11/24
 */
class LockOwnerIdsTest {

    /** 同应用名连续生成 1000 次互不相同——容器内各副本（同应用名、同 PID）不撞标识 */
    @Test
    void 同应用名_连续生成_互不相同() {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            ids.add(LockOwnerIds.generate("order-svc"));
        }
        assertThat(ids).hasSize(1000);
    }

    /** 格式：应用名@主机名:pid#8 位十六进制随机串 */
    @Test
    void 格式_应用名主机pid随机串() {
        String id = LockOwnerIds.generate("order-svc");
        assertThat(id).startsWith("order-svc@").contains("#");
        String nonce = id.substring(id.indexOf('#') + 1);
        assertThat(nonce).hasSize(8).matches("[0-9a-f]{8}");
        // 主机名与 pid 段之间有冒号分隔（pid 来自 JVM 名，非数字也不崩）
        assertThat(id.substring(0, id.indexOf('#'))).contains(":");
    }

    /** 应用名为空或空白时回落 unknown（spring.application.name 未配置的工程） */
    @Test
    void 应用名缺失_回落unknown() {
        assertThat(LockOwnerIds.generate(null)).startsWith("unknown@");
        assertThat(LockOwnerIds.generate("   ")).startsWith("unknown@");
    }
}
