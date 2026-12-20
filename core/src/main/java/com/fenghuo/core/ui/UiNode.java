package com.fenghuo.core.ui;

/**
 * 所有 UI 元素的抽象基类。
 *
 * 只负责「位置 + 可见性 + 命中测试 + 绘制入口」，
 * 具体长什么样由子类覆盖 draw(UiSkin)。整棵控件树共用同一个 UiSkin，
 * 因此批次与颜色都是集中管理的，不会出现各画各的 begin/end。
 */
public abstract class UiNode {

    public float x;
    public float y;
    public float w;
    public float h;

    public boolean visible = true;
    public boolean enabled = true;
    public float alpha = 1f;

    protected UiNode() {}

    protected UiNode(float x, float y, float w, float h) {
        set(x, y, w, h);
    }

    public UiNode set(float x, float y, float w, float h) {
        this.x = x;
        this.y = y;
        this.w = w;
        this.h = h;
        return this;
    }

    public boolean contains(float mx, float my) {
        return visible && mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    public boolean intersects(float rx, float ry, float rw, float rh) {
        return visible && x < rx + rw && x + w > rx && y < ry + rh && y + h > ry;
    }

    public float centerX() {
        return x + w * 0.5f;
    }

    public float centerY() {
        return y + h * 0.5f;
    }

    /** 唯一对外绘制入口：统一处理可见性与整体透明度。 */
    public final void render(UiSkin skin) {
        if (!visible || alpha <= 0.004f || w <= 0f || h <= 0f) return;
        draw(skin);
    }

    protected abstract void draw(UiSkin skin);
}