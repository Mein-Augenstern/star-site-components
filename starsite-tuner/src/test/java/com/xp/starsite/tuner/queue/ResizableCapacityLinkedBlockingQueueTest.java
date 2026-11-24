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
package com.xp.starsite.tuner.queue;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * 可变容量队列测试（正确性关键件——独立实现：无界容器 + 准入锁）：容量准入精确性
 * （并发下不超容）/ 收缩软水位线（已入队不丢，新 offer 拒绝）/ 扩容唤醒 / 阻塞 put 被
 * 每个移除路径唤醒 / 限时 offer / 缩放压力下恰好送达一次 / TPE 集成（拒绝语义）/ 基础契约。
 *
 * @author muyi
 * @date 2026/11/14
 */
class ResizableCapacityLinkedBlockingQueueTest {

    /** 并发准入精确性：16 线程各 offer 到容量 100——恰 100 成功，size 不超容 */
    @Test
    void concurrentOfferNeverExceedsCapacity() throws Exception {
        ResizableCapacityLinkedBlockingQueue<Integer> queue = new ResizableCapacityLinkedBlockingQueue<Integer>(100);
        int threads = 16;
        CountDownLatch start = new CountDownLatch(threads);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger accepted = new AtomicInteger();
        for (int t = 0; t < threads; t++) {
            final int base = t * 100;
            new Thread(() -> {
                start.countDown();
                try {
                    start.await();
                    for (int i = 0; i < 100; i++) {
                        if (queue.offer(base + i)) {
                            accepted.incrementAndGet();
                        }
                    }
                } catch (Exception ignored) {
                    // 断言在终态
                } finally {
                    done.countDown();
                }
            }).start();
        }
        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(accepted.get()).isEqualTo(100);
        assertThat(queue.size()).isEqualTo(100);
    }

    /** 收缩软水位线：1000→100，已入队 800 不丢（drain 验证），期间新 offer 被拒 */
    @Test
    void shrinkIsSoftWatermark() {
        ResizableCapacityLinkedBlockingQueue<Integer> queue = new ResizableCapacityLinkedBlockingQueue<Integer>(1000);
        for (int i = 0; i < 800; i++) {
            assertThat(queue.offer(i)).isTrue();
        }
        queue.setCapacity(100);
        assertThat(queue.size()).isEqualTo(800); // 已入队不驱逐
        assertThat(queue.offer(9999)).isFalse(); // 新元素拒收
        // 消化 701 个后 size=99 < 新容量——恢复接收（size=100 时恰满，offer 正确被拒）
        List<Integer> drained = new ArrayList<>();
        queue.drainTo(drained, 701);
        assertThat(drained).hasSize(701);
        assertThat(queue.size()).isEqualTo(99);
        assertThat(queue.offer(9999)).isTrue();
    }

    /** 扩容立即可见 + getCapacity/remainingCapacity */
    @Test
    void growImmediatelyVisible() {
        ResizableCapacityLinkedBlockingQueue<Integer> queue = new ResizableCapacityLinkedBlockingQueue<Integer>(10);
        for (int i = 0; i < 10; i++) {
            queue.offer(i);
        }
        assertThat(queue.offer(99)).isFalse();
        assertThat(queue.remainingCapacity()).isZero();
        queue.setCapacity(50);
        assertThat(queue.getCapacity()).isEqualTo(50);
        assertThat(queue.offer(99)).isTrue();
        assertThat(queue.remainingCapacity()).isEqualTo(39);
    }

    /** put/take 往返（阻塞语义）+ take 后腾容量唤醒语义（经 take 驱动） */
    @Test
    void putTakeRoundTrip() throws Exception {
        ResizableCapacityLinkedBlockingQueue<Integer> queue = new ResizableCapacityLinkedBlockingQueue<Integer>(3);
        queue.put(1);
        queue.put(2);
        queue.put(3);
        assertThat(queue.take()).isEqualTo(1); // 腾容量——put 若在等待将被唤醒
        assertThat(queue.take()).isEqualTo(2);
        assertThat(queue.poll(100, TimeUnit.MILLISECONDS)).isEqualTo(3);
        assertThat(queue.poll(50, TimeUnit.MILLISECONDS)).isNull(); // 超时语义
    }

    /** 构造/setCapacity 非法容量快速失败 */
    @Test
    void invalidCapacityRejected() {
        assertThatThrownByByDesign(() -> new ResizableCapacityLinkedBlockingQueue<>(0));
        ResizableCapacityLinkedBlockingQueue queue = new ResizableCapacityLinkedBlockingQueue<>(10);
        assertThatThrownByByDesign(() -> queue.setCapacity(0));
        assertThatThrownByByDesign(() -> queue.setCapacity(-5));
        assertThat(queue.getCapacity()).isEqualTo(10); // 非法调整不生效
    }

    /** remove/contains/iterator/clear 基础契约 */
    @Test
    void basicCollectionContract() {
        ResizableCapacityLinkedBlockingQueue<String> queue = new ResizableCapacityLinkedBlockingQueue<String>(10);
        queue.offer("a");
        queue.offer("b");
        queue.offer("c");
        assertThat(queue.contains("b")).isTrue();
        assertThat(queue.contains("z")).isFalse();
        assertThat(queue.remove("b")).isTrue();
        assertThat(queue.contains("b")).isFalse();
        ArrayList seen = new ArrayList<>();
        for (String s : queue) {
            seen.add(s);
        }
        assertThat(seen).containsExactly("a", "c");
        queue.clear();
        assertThat(queue).isEmpty();
    }

    /** TPE 集成：收缩队列 + max 满 → 拒绝语义触发（backpressure 端到端） */
    @Test
    void threadPoolIntegrationRejectsWhenShrunk() throws Exception {
        ResizableCapacityLinkedBlockingQueue<Runnable> queue = new ResizableCapacityLinkedBlockingQueue<Runnable>(2);
        AtomicInteger rejected = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 4, 60, TimeUnit.SECONDS, queue,
                r -> {
                    Thread t = new Thread(r, "tuner-q-test");
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.AbortPolicy());
        // 6 个长任务：2 core 占满 → 2 扩到 max → 2 入队
        CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < 6; i++) {
            pool.execute(() -> {
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        // 6 任务：t1/t2 占 core，t3/t4 入队（容量 2 满），t5/t6 offer 失败 → TPE 扩线程到 max
        assertThat(pool.getActiveCount()).isEqualTo(4); // core+max 扩容
        assertThat(queue.size()).isEqualTo(2);
        // 收缩队列到 1（软水位线：已入队 2 保留，新 offer 拒）→ 后续任务被 TPE 拒绝
        queue.setCapacity(1);
        try {
            pool.execute(() -> { });
            throw new AssertionError("应触发拒绝");
        } catch (java.util.concurrent.RejectedExecutionException expected) {
            rejected.incrementAndGet();
        }
        assertThat(rejected.get()).isEqualTo(1);
        release.countDown();
        pool.shutdownNow();
    }

    /** 断言 helper（异常类型+消息锚点统一） */
    private static void assertThatThrownByByDesign(Runnable action) {
        org.assertj.core.api.Assertions.assertThatThrownBy(action::run)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("容量必须为正");
    }

    /** 满队列上的 put 挂起；取走一个后被唤醒放行 */
    @Test
    void blockedPutWokenByTake() throws Exception {
        ResizableCapacityLinkedBlockingQueue<Integer> queue = new ResizableCapacityLinkedBlockingQueue<Integer>(1);
        queue.put(1);
        java.util.concurrent.atomic.AtomicInteger putDone = new java.util.concurrent.atomic.AtomicInteger(-1);
        Thread producer = blockedPutThread(queue, 2, putDone);
        producer.start();
        Thread.sleep(150);
        assertThat(putDone.get()).isEqualTo(-1); // 满：put 仍挂起
        assertThat(queue.take()).isEqualTo(1);
        producer.join(5_000);
        assertThat(putDone.get()).isEqualTo(2);
        assertThat(queue.take()).isEqualTo(2);
    }

    /** 满队列上的 put 挂起；扩容后被唤醒放行（无需任何取走） */
    @Test
    void blockedPutWokenByGrowth() throws Exception {
        ResizableCapacityLinkedBlockingQueue<Integer> queue = new ResizableCapacityLinkedBlockingQueue<Integer>(1);
        queue.put(1);
        java.util.concurrent.atomic.AtomicInteger putDone = new java.util.concurrent.atomic.AtomicInteger(-1);
        Thread producer = blockedPutThread(queue, 2, putDone);
        producer.start();
        Thread.sleep(150);
        assertThat(putDone.get()).isEqualTo(-1);
        queue.setCapacity(2);
        producer.join(5_000);
        assertThat(putDone.get()).isEqualTo(2);
        assertThat(queue.size()).isEqualTo(2);
    }

    /**
     * 每个移除路径都不能漏唤醒：满队列上的阻塞 put 必须被 take/poll/限时 poll/
     * drainTo/remove/clear/迭代器 remove 逐一路径解除。
     */
    @Test
    void blockedPutWokenByEveryRemovalPath() throws Exception {
        java.util.List<java.util.function.Consumer<ResizableCapacityLinkedBlockingQueue<Integer>>> paths =
                java.util.Arrays.asList(
                        q -> {
                            try {
                                q.take();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        },
                        q -> q.poll(),
                        q -> {
                            try {
                                q.poll(1, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        },
                        q -> q.drainTo(new ArrayList<Integer>(), 1),
                        q -> q.remove(1),
                        q -> {
                            java.util.Iterator<Integer> it = q.iterator();
                            it.next();
                            it.remove();
                        },
                        q -> q.clear());
        for (java.util.function.Consumer<ResizableCapacityLinkedBlockingQueue<Integer>> path : paths) {
            assertBlockedPutReleased(path);
        }
    }

    /** 限时 offer：满时超时返回 false；等待期间扩容则成功 */
    @Test
    void timedOfferTimesOutWhenFullAndSucceedsAfterGrowth() throws Exception {
        ResizableCapacityLinkedBlockingQueue<Integer> queue = new ResizableCapacityLinkedBlockingQueue<Integer>(1);
        assertThat(queue.offer(1, 1, TimeUnit.SECONDS)).isTrue();
        long t0 = System.nanoTime();
        assertThat(queue.offer(2, 150, TimeUnit.MILLISECONDS)).isFalse();
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isGreaterThanOrEqualTo(120L);

        java.util.concurrent.atomic.AtomicReference<Boolean> result =
                new java.util.concurrent.atomic.AtomicReference<Boolean>();
        Thread producer = new Thread(() -> {
            try {
                result.set(queue.offer(3, 5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        producer.setDaemon(true);
        producer.start();
        Thread.sleep(150);
        assertThat(result.get()).isNull(); // 仍在等容量
        queue.setCapacity(4);
        producer.join(5_000);
        assertThat(result.get()).isTrue();
        assertThat(queue.size()).isEqualTo(2);
    }

    /**
     * 多生产者/多消费者 + 运行中反复缩放容量：元素恰好送达一次、无死锁、
     * 在队元素数始终不超过期间出现过的最大容量。
     */
    @Test
    void stressWithResizesDeliversExactlyOnce() throws Exception {
        final int producersCount = 4;
        final int perProducer = 2000;
        final int consumersCount = 4;
        final int total = producersCount * perProducer;
        final int maxCapacity = 200;
        ResizableCapacityLinkedBlockingQueue<Integer> queue =
                new ResizableCapacityLinkedBlockingQueue<Integer>(50);
        java.util.Set<Integer> received = java.util.concurrent.ConcurrentHashMap.newKeySet();
        java.util.concurrent.atomic.AtomicInteger receivedCount = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger maxObserved = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch producersDone = new CountDownLatch(producersCount);
        CountDownLatch everyoneDone = new CountDownLatch(producersCount + consumersCount + 1);
        for (int p = 0; p < producersCount; p++) {
            final int base = p * perProducer;
            new Thread(() -> {
                try {
                    for (int i = 0; i < perProducer; i++) {
                        queue.put(base + i);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    producersDone.countDown();
                    everyoneDone.countDown();
                }
            }, "q-stress-producer-" + p).start();
        }
        for (int c = 0; c < consumersCount; c++) {
            new Thread(() -> {
                try {
                    while (receivedCount.get() < total) {
                        Integer x = queue.poll(200, TimeUnit.MILLISECONDS);
                        if (x != null) {
                            received.add(x);
                            receivedCount.incrementAndGet();
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    everyoneDone.countDown();
                }
            }, "q-stress-consumer-" + c).start();
        }
        new Thread(() -> {
            java.util.Random rnd = new java.util.Random(20261124L);
            try {
                while (producersDone.getCount() > 0) {
                    queue.setCapacity(1 + rnd.nextInt(maxCapacity));
                    maxObserved.accumulateAndGet(queue.size(), Math::max);
                    Thread.sleep(1);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                everyoneDone.countDown();
            }
        }, "q-stress-resizer").start();
        assertThat(everyoneDone.await(60, TimeUnit.SECONDS))
                .as("全部线程应在限时内结束（无死锁/无丢唤醒）").isTrue();
        assertThat(receivedCount.get()).isEqualTo(total);
        assertThat(received).as("恰好送达一次").hasSize(total);
        assertThat(queue).isEmpty();
        assertThat(maxObserved.get()).isLessThanOrEqualTo(maxCapacity);
    }

    /**
     * 构造"挂起的 put"线程（put 返回后把元素值写入 done 标记）。
     *
     * @param queue 队列
     * @param value 待放入的元素
     * @param done  完成标记（初值 -1）
     * @return 守护线程（未启动）
     */
    private static Thread blockedPutThread(ResizableCapacityLinkedBlockingQueue<Integer> queue, int value,
                                           java.util.concurrent.atomic.AtomicInteger done) {
        Thread producer = new Thread(() -> {
            try {
                queue.put(value);
                done.set(value);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "q-blocked-put");
        producer.setDaemon(true);
        return producer;
    }

    /**
     * 满队列（容量 2，已放 2 个）上挂起一个 put；执行解除动作后断言该 put 完成。
     *
     * @param unblock 解除动作
     */
    private static void assertBlockedPutReleased(
            java.util.function.Consumer<ResizableCapacityLinkedBlockingQueue<Integer>> unblock)
            throws Exception {
        ResizableCapacityLinkedBlockingQueue<Integer> queue = new ResizableCapacityLinkedBlockingQueue<Integer>(2);
        queue.put(1);
        queue.put(2);
        java.util.concurrent.atomic.AtomicInteger putDone = new java.util.concurrent.atomic.AtomicInteger(-1);
        Thread producer = blockedPutThread(queue, 3, putDone);
        producer.start();
        Thread.sleep(100);
        assertThat(putDone.get()).isEqualTo(-1); // 满：put 已挂起
        unblock.accept(queue);
        producer.join(5_000);
        assertThat(putDone.get()).as("解除动作后阻塞的 put 应完成").isEqualTo(3);
    }
}
