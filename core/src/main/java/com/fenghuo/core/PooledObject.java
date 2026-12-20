package com.fenghuo.core;

/**
 * 可池化对象基类：统一「初始化 / 复用取出 / 回收 / 销毁」四段生命周期。
 *
 * 弹道、粒子、爆炸、烟尘这类每帧高频生灭的东西都继承它，配合 ObjectPool 使用：
 *   Model.Particle p = particlePool.obtain().init(x, y, color, kind);
 *   particlePool.recycle(p);   // 生命周期结束后必须归还，否则池子拿不到对象、又开始 new
 *
 * 约定：
 *  - onObtain()  对象被取出（首次创建或复用）时调用，放轻量初始化；
 *  - onRecycle() 归还前调用，必须把引用型字段置空，防止把旧 World/Target 拴在池里泄漏；
 *  - onDestroy() 池子收缩或清空时调用，释放非内存资源（纹理、FBO 等）。
 *  - 任何情况下都不要在业务代码里 new 这些对象，一律走池。
 */
public abstract class PooledObject {
    /** 是否正在被业务使用（debug 用：重复归还会被池子拒绝并记录） */
    boolean pooledActive;

    /** 取出/新建时调用 */
    protected void onObtain() { }

    /** 归还前调用：清空引用型字段 */
    protected void onRecycle() { }

    /** 池子销毁时调用：释放非内存资源 */
    protected void onDestroy() { }
}