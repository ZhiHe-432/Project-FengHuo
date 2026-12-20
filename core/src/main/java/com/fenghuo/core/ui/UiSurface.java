package com.fenghuo.core.ui;

/**
 * 看得见的矩形面：底板填充 + 描边 + 四角饰线。
 * 面板、按钮、卡片、页签都从这里派生，样式差异靠覆盖 resolveFill/resolveBorder 表达。
 */
public class UiSurface extends UiNode {

    public int fill = UiTheme.BTN_FILL;
    /** -1 表示不需要 hover 变色。 */
    public int fillHover = -1;
    public int border = UiTheme.GOLD_LINE;
    public float borderW = UiTheme.BORDER_W;
    public boolean cornerMark = true;
    public float cornerLen = UiTheme.CORNER_LEN;

    public boolean hovered;

    public UiSurface() {}

    public UiSurface(float x, float y, float w, float h) {
        super(x, y, w, h);
    }

    protected int resolveFill() {
        return hovered && fillHover != -1 ? fillHover : fill;
    }

    protected int resolveBorder() {
        return border;
    }

    @Override
    protected void draw(UiSkin skin) {
        paintBox(skin, resolveFill(), resolveBorder());
    }

    protected void paintBox(UiSkin skin, int f, int b) {
        if (f != 0) {
            skin.fill();
            tint(skin, f);
            skin.shapes().rect(x, y, w, h);
        }
        if (b != 0 && borderW > 0f) {
            skin.line();
            tint(skin, b);
            skin.shapes().rect(x, y, w, h);
            if (cornerMark) {
                paintCorners(skin, b);
            }
        }
    }

    /** 四角饰线：只画角部一小段，营造"框住"的观感。 */
    protected void paintCorners(UiSkin skin, int b) {
        float cl = Math.min(cornerLen, Math.min(w, h) * 0.5f);
        tint(skin, b);
        float x1 = x + w;
        float y1 = y + h;
        skin.shapes().line(x, y, x + cl, y);
        skin.shapes().line(x, y, x, y + cl);
        skin.shapes().line(x1, y, x1 - cl, y);
        skin.shapes().line(x1, y, x1, y + cl);
        skin.shapes().line(x, y1, x + cl, y1);
        skin.shapes().line(x, y1, x, y1 - cl);
        skin.shapes().line(x1, y1, x1 - cl, y1);
        skin.shapes().line(x1, y1, x1, y1 - cl);
    }

    /** 按 ARGB 取色并叠加节点整体透明度。 */
    protected static void tint(UiSkin skin, int argb) {
        int a = argb >>> 24;
        float av = a == 0 ? 1f : a / 255f;
        skin.shapes().setColor(skin.color(argb & 0xFFFFFF, av));
    }

    /** 带节点 alpha 的取色。 */
    protected void tintSelf(UiSkin skin, int argb) {
        int a = argb >>> 24;
        float av = (a == 0 ? 1f : a / 255f) * alpha;
        skin.shapes().setColor(skin.color(argb & 0xFFFFFF, av));
    }
}