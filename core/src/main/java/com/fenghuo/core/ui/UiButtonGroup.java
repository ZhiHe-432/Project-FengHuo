package com.fenghuo.core.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * 按钮组：把一排/一列按钮收成一个整体。
 *
 * 布局、绘制、命中测试、hover 状态都在这里统一处理，
 * 以后新增按钮只要 add 一次，不必再复制一遍坐标运算与自绘代码。
 */
public class UiButtonGroup extends UiNode {

    public final List<UiButton> buttons = new ArrayList<>();
    public boolean horizontal = true;
    public float gap = 6f;
    /** 开启后按组区域自动均分排布。 */
    public boolean autoLayout = false;
    /** 组内 hover 互斥，避免多个按钮同时高亮。 */
    public boolean exclusiveHover = true;

    public UiButtonGroup() {
    }

    public UiButtonGroup(float x, float y, float w, float h) {
        super(x, y, w, h);
    }

    public <T extends UiButton> T add(T button) {
        buttons.add(button);
        if (autoLayout) layout();
        return button;
    }

    public UiButtonGroup gap(float value) {
        this.gap = value;
        return this;
    }

    public UiButtonGroup horizontal(boolean flag) {
        this.horizontal = flag;
        return this;
    }

    /** 在组区域内均分排布。 */
    public void layout() {
        int n = buttons.size();
        if (n == 0) return;
        if (horizontal) {
            float each = (w - gap * (n - 1)) / n;
            for (int i = 0; i < n; i++) {
                UiButton b = buttons.get(i);
                b.set(x + i * (each + gap), y, each, h);
            }
        } else {
            float each = (h - gap * (n - 1)) / n;
            for (int i = 0; i < n; i++) {
                UiButton b = buttons.get(i);
                b.set(x, y + i * (each + gap), w, each);
            }
        }
    }

    /** 更新 hover/按下态，返回被命中的按钮（无则 null）。 */
    public UiButton hit(float mx, float my) {
        UiButton found = null;
        for (int i = 0; i < buttons.size(); i++) {
            UiButton b = buttons.get(i);
            boolean on = enabled && b.enabled && b.contains(mx, my);
            if (on) {
                found = b;
                if (exclusiveHover) break;
            }
        }
        for (int i = 0; i < buttons.size(); i++) {
            UiButton b = buttons.get(i);
            b.hovered = exclusiveHover ? (b == found) : (enabled && b.enabled && b.contains(mx, my));
        }
        return found;
    }

    public UiButton selected() {
        for (int i = 0; i < buttons.size(); i++) {
            UiButton b = buttons.get(i);
            if (b instanceof UiChipButton && ((UiChipButton) b).selected) return b;
            if (b instanceof UiTabButton && ((UiTabButton) b).selected) return b;
        }
        return null;
    }

    /** 单选：清掉其余选中态。 */
    public void selectOnly(UiButton target) {
        for (int i = 0; i < buttons.size(); i++) {
            UiButton b = buttons.get(i);
            if (b instanceof UiChipButton) ((UiChipButton) b).selected = (b == target);
            if (b instanceof UiTabButton) ((UiTabButton) b).selected = (b == target);
        }
    }

    @Override
    protected void draw(UiSkin skin) {
        for (int i = 0; i < buttons.size(); i++) {
            buttons.get(i).render(skin);
        }
    }
}