package com.fenghuo.core;

import java.util.ArrayDeque;
import java.util.function.Supplier;

/**
 * 通用对象池：预创建 → 取出复用 → 归还入栈 → 定期收缩/清空，全过程零 GC 压力。
 *
 * 与 PooledObject 配套：obtain() 会调用 onObtain()，recycle() 会调用 onRecycle()，
 * clear() 会调用 onDestroy()。池子自带上限 maxFree，防止空闲对象无限堆积。
 */
public final class ObjectPool<T extends PooledObject> {
    private final String name;
    private final Supplier<T> factory;
    private final ArrayDeque<T> free = new ArrayDeque<>();
    private final int maxFree;

    private int created;     // 累计创建数
    private int live;        // 当前借出数
    private int peakLive;    // 峰值借出数
    private int reused;      // 累计复用次数（obtain 命中空闲栈）
    private int recycled;    // 累计归还次数
    private int dropped;     // 因超出 maxFree 被直接丢弃的数量

    public ObjectPool(String name, Supplier<T> factory, int prewarm, int maxFree) {
        this.name = name;
        this.factory = factory;
        this.maxFree = Math.max(16, maxFree);
        for (int i = 0; i < prewarm; i++) {
            T o = factory.get();
            o.pooledActive = false;
            free.push(o);
            created++;
        }
    }

    /** 取出一个可用对象（优先复用空闲栈，空了才新建） */
    public T obtain() {
        T o = free.poll();
        if (o == null) {
            o = factory.get();
            created++;
        } else {
            reused++;
        }
        o.pooledActive = true;
        o.onObtain();
        live++;
        if (live > peakLive) peakLive = live;
        return o;
    }

    /** 归还：清字段 → 入栈（或超上限丢弃） */
    public void recycle(T o) {
        if (o == null) return;
        if (!o.pooledActive) return;          // 重复归还直接忽略，避免同一对象被借出两次
        o.pooledActive = false;
        o.onRecycle();
        live--;
        if (live < 0) live = 0;
        recycled++;
        if (free.size() >= maxFree) {
            o.onDestroy();
            dropped++;
            return;
        }
        free.push(o);
    }

    /** 批量归还（清理容器时用） */
    public void recycleAll(java.util.List<T> list) {
        for (int i = 0; i < list.size(); i++) recycle(list.get(i));
        list.clear();
    }

    /** 清空池子：空闲对象走 onDestroy，借出的对象只标记，等归还后自然销毁 */
    public void clear() {
        while (!free.isEmpty()) free.poll().onDestroy();
    }

    /** 空闲对象过多时收缩到 keep 个（对局结束、切场景时调用） */
    public void shrink(int keep) {
        while (free.size() > Math.max(0, keep)) free.poll().onDestroy();
    }

    public int live() { return live; }
    public int freeCount() { return free.size(); }
    public int created() { return created; }
    public int peakLive() { return peakLive; }
    public int reused() { return reused; }
    public int recycled() { return recycled; }
    public int dropped() { return dropped; }

    /** 一行诊断：池名 live/free/created/peak/reuse/回收/丢弃 */
    @Override public String toString() {
        return name + " live=" + live + " free=" + free.size() + " created=" + created
            + " peak=" + peakLive + " reuse=" + reused + " recycled=" + recycled + " dropped=" + dropped;
    }
}