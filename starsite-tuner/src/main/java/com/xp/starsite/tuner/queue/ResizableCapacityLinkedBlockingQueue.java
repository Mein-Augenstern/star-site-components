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

import java.util.AbstractQueue;
import java.util.Collection;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 可变容量阻塞队列（美团《Java 线程池实现原理及其在美团业务中的实践》同源方案）：
 * 给 {@link java.util.concurrent.ThreadPoolExecutor} 提供运行时可调的背压水位——
 * tuner 引擎按预案切换 queueCapacity（收缩=软水位线：已入队元素不丢弃，仅拒绝
 * 新元素直至消化到新容量）。
 *
 * <p><b>实现</b>（独立实现，只调用 JDK 公开 API，不包含任何 JDK 源码——全库保持
 * 纯 Apache-2.0）：JDK 的<b>无界</b> {@link LinkedBlockingQueue} 作节点容器，容量
 * 约束由本类的准入锁承担：
 * <ul>
 *   <li>生产者在准入锁内完成"判定未满 + 入队"——两步原子，并发下恰好不超容；</li>
 *   <li>消费者直接走容器的 take/poll，不经准入锁（生产与消费互不阻塞）；</li>
 *   <li>腾出容量（取走/排空/移除）与扩容时唤醒等容的生产者。</li>
 * </ul>
 *
 * <p><b>正确性要点</b>：
 * <ul>
 *   <li>{@code capacity} volatile——tuner 引擎单写（per-pool 锁内）、生产者多读；</li>
 *   <li>每个移除路径（take/poll/drainTo/remove/clear/迭代器 remove）成功后都唤醒——
 *       漏一条路径就会出现"有空位但生产者一直睡"的丢唤醒；</li>
 *   <li>收缩即软水位线：size ≥ 新容量时 offer 拒绝/put 等待，不驱逐已入队元素。</li>
 * </ul>
 *
 * <p>不做 Serializable（线程池内存队列无序列化场景——有意裁剪）。
 *
 * @author muyi
 * @date 2026/11/14
 */
public class ResizableCapacityLinkedBlockingQueue<E> extends AbstractQueue<E>
        implements BlockingQueue<E> {

    /** 节点容器（无界：恒不拒收，容量约束由准入锁承担） */
    private final LinkedBlockingQueue<E> buffer = new LinkedBlockingQueue<E>();

    /** 容量（volatile：tuner 引擎单写、生产者多读） */
    private volatile int capacity;

    /** 准入锁：串行化生产者的"判定未满 + 入队" */
    private final ReentrantLock admission = new ReentrantLock();

    /** 未满条件：满时生产者在此等待，腾出容量或扩容时被唤醒 */
    private final Condition notFull = admission.newCondition();

    /**
     * 构造（容量必须为正——0 容量队列无 TPE 语义）。
     *
     * @param capacity 初始容量
     * @throws IllegalArgumentException 容量非正
     */
    public ResizableCapacityLinkedBlockingQueue(int capacity) {
        requirePositive(capacity);
        this.capacity = capacity;
    }

    /**
     * 读取当前容量。
     *
     * @return 容量
     */
    public int getCapacity() {
        return capacity;
    }

    /**
     * 运行时调整容量（tuner 引擎按预案调用；收缩=软水位线：不驱逐已入队元素，
     * 仅在 size ≥ 新容量期间拒绝新 offer；扩容唤醒等容生产者）。
     * 线程安全：volatile 写；并发 setCapacity 由调用方（tuner per-pool 锁）保证串行。
     *
     * @param capacity 新容量（正数）
     * @throws IllegalArgumentException 容量非正（不生效）
     */
    public void setCapacity(int capacity) {
        requirePositive(capacity);
        int old = this.capacity;
        this.capacity = capacity;
        if (capacity > old) {
            // 扩容：可能有生产者正因旧容量不足在等——全部唤醒重查
            releaseAll();
        }
    }

    /**
     * 队尾插入（不等待：容量满直接拒绝）。
     *
     * @param e 元素
     * @return true 成功；容量满 false
     */
    @Override
    public boolean offer(E e) {
        Objects.requireNonNull(e);
        admission.lock();
        try {
            if (buffer.size() >= capacity) {
                return false;
            }
            buffer.offer(e);
            return true;
        } finally {
            admission.unlock();
        }
    }

    /**
     * 队尾插入（可中断等待容量）。
     *
     * @param e       元素
     * @throws InterruptedException 等待中被中断
     */
    @Override
    public void put(E e) throws InterruptedException {
        Objects.requireNonNull(e);
        admission.lockInterruptibly();
        try {
            while (buffer.size() >= capacity) {
                notFull.await();
            }
            buffer.offer(e);
        } finally {
            admission.unlock();
        }
    }

    /**
     * 队尾插入（限时等待容量）。
     *
     * @param e       元素
     * @param timeout 等待时长
     * @param unit    等待时长单位
     * @return true 成功；超时 false
     * @throws InterruptedException 等待中被中断
     */
    @Override
    public boolean offer(E e, long timeout, TimeUnit unit) throws InterruptedException {
        Objects.requireNonNull(e);
        long nanos = unit.toNanos(timeout);
        admission.lockInterruptibly();
        try {
            while (buffer.size() >= capacity) {
                if (nanos <= 0L) {
                    return false;
                }
                nanos = notFull.awaitNanos(nanos);
            }
            buffer.offer(e);
            return true;
        } finally {
            admission.unlock();
        }
    }

    /**
     * 队头取出（可中断等待元素；取走后若此前为满则唤醒等容生产者）。
     *
     * @return 队头元素
     * @throws InterruptedException 等待中被中断
     */
    @Override
    public E take() throws InterruptedException {
        boolean wasFull = buffer.size() >= capacity;
        E x = buffer.take();
        if (wasFull) {
            releaseOne();
        }
        return x;
    }

    /**
     * 队头取出（不等待）。
     *
     * @return 队头元素；队空 null
     */
    @Override
    public E poll() {
        boolean wasFull = buffer.size() >= capacity;
        E x = buffer.poll();
        if (x != null && wasFull) {
            releaseOne();
        }
        return x;
    }

    /**
     * 队头取出（限时等待元素）。
     *
     * @param timeout 等待时长
     * @param unit    等待时长单位
     * @return 队头元素；超时 null
     * @throws InterruptedException 等待中被中断
     */
    @Override
    public E poll(long timeout, TimeUnit unit) throws InterruptedException {
        boolean wasFull = buffer.size() >= capacity;
        E x = buffer.poll(timeout, unit);
        if (x != null && wasFull) {
            releaseOne();
        }
        return x;
    }

    /**
     * 查看队头（不移除）。
     *
     * @return 队头元素；队空 null
     */
    @Override
    public E peek() {
        return buffer.peek();
    }

    /**
     * 当前元素个数（近似值：并发下读到的是调用瞬间的计数）。
     *
     * @return 元素个数
     */
    @Override
    public int size() {
        return buffer.size();
    }

    /**
     * 剩余容量（收缩后已入队元素超过新容量时为 0）。
     *
     * @return 剩余容量
     */
    @Override
    public int remainingCapacity() {
        return Math.max(0, capacity - buffer.size());
    }

    /**
     * 判断包含（弱一致：并发修改下结果为近似值）。
     *
     * @param o 元素
     * @return true 包含
     */
    @Override
    public boolean contains(Object o) {
        return buffer.contains(o);
    }

    /**
     * 移除一个相等元素（成功后唤醒等容生产者——腾出了容量）。
     *
     * @param o 元素
     * @return true 移除成功
     */
    @Override
    public boolean remove(Object o) {
        boolean removed = buffer.remove(o);
        if (removed) {
            releaseAll();
        }
        return removed;
    }

    /**
     * 排空全部元素到目标集合（成功排空后唤醒等容生产者）。
     *
     * @param c 目标集合
     * @return 排空个数
     */
    @Override
    public int drainTo(Collection<? super E> c) {
        return drainTo(c, Integer.MAX_VALUE);
    }

    /**
     * 最多排空 maxElements 个元素到目标集合（成功排空后唤醒等容生产者）。
     *
     * @param c           目标集合
     * @param maxElements 最多排空个数
     * @return 排空个数
     */
    @Override
    public int drainTo(Collection<? super E> c, int maxElements) {
        int taken = buffer.drainTo(c, maxElements);
        if (taken > 0) {
            releaseAll();
        }
        return taken;
    }

    /**
     * 清空（成功后唤醒等容生产者）。
     */
    @Override
    public void clear() {
        boolean hadElements = !buffer.isEmpty();
        buffer.clear();
        if (hadElements) {
            releaseAll();
        }
    }

    /**
     * 弱一致迭代器（不抛 ConcurrentModificationException）；其 remove 成功后唤醒
     * 等容生产者。
     *
     * @return 迭代器
     */
    @Override
    public Iterator<E> iterator() {
        final Iterator<E> delegate = buffer.iterator();
        return new Iterator<E>() {

            /** {@inheritDoc} */
            @Override
            public boolean hasNext() {
                return delegate.hasNext();
            }

            /** {@inheritDoc} */
            @Override
            public E next() {
                return delegate.next();
            }

            /** {@inheritDoc} */
            @Override
            public void remove() {
                delegate.remove();
                releaseAll();
            }
        };
    }

    /**
     * 校验容量为正。
     *
     * @param capacity 容量
     * @throws IllegalArgumentException 容量非正
     */
    private static void requirePositive(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("容量必须为正: " + capacity);
        }
    }

    /**
     * 腾出一个名额：唤醒一个等容生产者（恰满时取走一个只多出一个名额；
     * 被唤醒者重查后若仍满会继续等）。
     */
    private void releaseOne() {
        admission.lock();
        try {
            notFull.signal();
        } finally {
            admission.unlock();
        }
    }

    /**
     * 腾出多个名额（排空/移除/清空）或扩容：唤醒全部等容生产者各自重查。
     */
    private void releaseAll() {
        admission.lock();
        try {
            notFull.signalAll();
        } finally {
            admission.unlock();
        }
    }
}
